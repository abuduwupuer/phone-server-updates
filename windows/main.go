package main

// Phone Server 电脑版 v2.5（Windows 独立程序，单文件，中文界面）
// 对标手机版核心：上传部署、多网站、PHP、数据库、域名、外网通道、
// 备份搬家、收款码、监控、设置。仅用 Go 标准库，数据在程序旁 PhoneServerData。

import (
	"archive/zip"
	"bufio"
	"bytes"
	"compress/gzip"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

const version = "v2.5.0"

var (
	mu       sync.Mutex
	dataDir  string
	exeDir   string
	cfg      Config
	running  = map[string]*runState{}
	logs     []string
	startAt  = time.Now()
	sessions = map[string]bool{}
	mysqlCmd *exec.Cmd
)

type Site struct {
	Name       string `json:"name"`
	Port       int    `json:"port"`
	Domain     string `json:"domain,omitempty"`
	CFToken    string `json:"cfToken,omitempty"`
	AccessPass string `json:"accessPass,omitempty"`
	AutoStart  bool   `json:"autoStart,omitempty"`
	Visits     int64  `json:"visits"`
	CreatedAt  string `json:"createdAt,omitempty"`
}
type Config struct {
	Sites     []Site `json:"sites"`
	AdminHash string `json:"adminHash,omitempty"`
	MgmtPort  int    `json:"mgmtPort,omitempty"`
}
type runState struct {
	srv           *http.Server
	phpCmd        *exec.Cmd
	tunnelCmd     *exec.Cmd
	tunnelURL     string
	tunnelOn      bool
	tunnelDesired bool
	tunnelChannel string
	tunnelLatency int64
	tunnelRetries int
	tunnelGen     int
	startedAt     time.Time
}

func main() {
	exe, _ := os.Executable()
	exeDir = filepath.Dir(exe)
	if v := os.Getenv("PHONESERVER_DATA"); v != "" {
		dataDir = v
	} else {
		dataDir = filepath.Join(exeDir, "PhoneServerData")
	}
	os.MkdirAll(filepath.Join(dataDir, "sites"), 0755)
	os.MkdirAll(filepath.Join(dataDir, "pay"), 0755)
	os.MkdirAll(filepath.Join(dataDir, "backups"), 0755)
	loadCfg()
	migrateOld()
	port := cfg.MgmtPort
	if port == 0 {
		port = 18080
	}
	if v := os.Getenv("PHONESERVER_PORT"); v != "" {
		if n, e := strconv.Atoi(v); e == nil {
			port = n
		}
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/", auth(ui))
	mux.HandleFunc("/api/login", login)
	mux.HandleFunc("/api/state", auth(state))
	mux.HandleFunc("/api/upload", auth(upload))
	mux.HandleFunc("/api/start", auth(startSite))
	mux.HandleFunc("/api/stop", auth(stopSite))
	mux.HandleFunc("/api/delete", auth(deleteSite))
	mux.HandleFunc("/api/site-settings", auth(siteSettings))
	mux.HandleFunc("/api/payqr", auth(payQR))
	mux.HandleFunc("/api/backup-site", auth(backupSite))
	mux.HandleFunc("/api/export-all", auth(exportAll))
	mux.HandleFunc("/api/import-all", auth(importAll))
	mux.HandleFunc("/api/tunnel", auth(tunnel))
	mux.HandleFunc("/api/domain-sync", auth(domainSync))
	mux.HandleFunc("/api/mysql", auth(mysqlCtl))
	mux.HandleFunc("/api/settings", auth(settings))
	mux.HandleFunc("/api/logs", auth(getLogs))
	addLog("Phone Server 电脑版 " + version + " 已启动")
	for _, s := range cfg.Sites {
		if s.AutoStart {
			go startSiteByName(s.Name)
		}
	}
	addr := fmt.Sprintf("127.0.0.1:%d", port)
	fmt.Printf("Phone Server 电脑版 %s 已启动，管理界面 http://%s\n", version, addr)
	if os.Getenv("PHONESERVER_NOBROWSER") == "" {
		go openBrowser("http://" + addr)
	}
	if err := http.ListenAndServe(addr, mux); err != nil {
		fmt.Println("启动失败（端口可能被占用）：", err)
		fmt.Println("按回车退出")
		bufio.NewReader(os.Stdin).ReadString('\n')
	}
}

func openBrowser(u string) {
	time.Sleep(500 * time.Millisecond)
	switch runtime.GOOS {
	case "windows":
		exec.Command("rundll32", "url.dll,FileProtocolHandler", u).Start()
	case "darwin":
		exec.Command("open", u).Start()
	default:
		exec.Command("xdg-open", u).Start()
	}
}

func cfgPath() string { return filepath.Join(dataDir, "config.json") }
func loadCfg() {
	b, err := os.ReadFile(cfgPath())
	if err == nil {
		json.Unmarshal(b, &cfg)
	}
}
func saveCfg() {
	b, _ := json.MarshalIndent(cfg, "", "  ")
	os.WriteFile(cfgPath(), b, 0600)
}
func migrateOld() {
	ents, _ := os.ReadDir(filepath.Join(dataDir, "sites"))
	known := map[string]bool{}
	nextPort := 8080
	for _, s := range cfg.Sites {
		known[s.Name] = true
		if s.Port >= nextPort {
			nextPort = s.Port + 1
		}
	}
	changed := false
	for _, e := range ents {
		if e.IsDir() && !known[e.Name()] {
			cfg.Sites = append(cfg.Sites, Site{Name: e.Name(), Port: nextPort, CreatedAt: time.Now().Format("2006-01-02 15:04")})
			nextPort++
			changed = true
		}
	}
	if changed {
		saveCfg()
	}
}
func findSite(name string) *Site {
	for i := range cfg.Sites {
		if cfg.Sites[i].Name == name {
			return &cfg.Sites[i]
		}
	}
	return nil
}
func siteRoot(name string) string { return filepath.Join(dataDir, "sites", name) }
func fileExists(p string) bool    { _, e := os.Stat(p); return e == nil }
func addLog(msg string) {
	mu.Lock()
	defer mu.Unlock()
	logs = append(logs, time.Now().Format("01-02 15:04:05")+" "+msg)
	if len(logs) > 500 {
		logs = logs[len(logs)-500:]
	}
}

func hashPass(p string) string {
	h := sha256.Sum256([]byte("phoneserver:" + p))
	return hex.EncodeToString(h[:])
}
func auth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if cfg.AdminHash != "" {
			c, _ := r.Cookie("ps_session")
			mu.Lock()
			ok := c != nil && sessions[c.Value]
			mu.Unlock()
			if !ok {
				if strings.HasPrefix(r.URL.Path, "/api/") {
					http.Error(w, "请先登录", 401)
					return
				}
				w.Header().Set("Content-Type", "text/html; charset=utf-8")
				fmt.Fprint(w, loginPage)
				return
			}
		}
		next(w, r)
	}
}
func login(w http.ResponseWriter, r *http.Request) {
	p := r.FormValue("password")
	if cfg.AdminHash != "" && hashPass(p) != cfg.AdminHash {
		http.Error(w, "密码不对", 401)
		return
	}
	b := make([]byte, 16)
	rand.Read(b)
	tok := hex.EncodeToString(b)
	mu.Lock()
	sessions[tok] = true
	mu.Unlock()
	http.SetCookie(w, &http.Cookie{Name: "ps_session", Value: tok, Path: "/", HttpOnly: true})
	fmt.Fprint(w, "登录成功")
}
func settings(w http.ResponseWriter, r *http.Request) {
	p := r.FormValue("adminPassword")
	mu.Lock()
	if p == "" {
		cfg.AdminHash = ""
		sessions = map[string]bool{}
	} else {
		cfg.AdminHash = hashPass(p)
	}
	saveCfg()
	mu.Unlock()
	addLog("管理密码已更新")
	if p == "" {
		fmt.Fprint(w, "已取消管理密码")
	} else {
		fmt.Fprint(w, "管理密码已设置，下次打开要登录")
	}
}

func lanIP() string {
	addrs, _ := net.InterfaceAddrs()
	for _, a := range addrs {
		if ipn, ok := a.(*net.IPNet); ok && !ipn.IP.IsLoopback() && ipn.IP.To4() != nil {
			return ipn.IP.String()
		}
	}
	return "127.0.0.1"
}
func findExe(names []string, subdirs []string) string {
	for _, n := range names {
		if p, err := exec.LookPath(n); err == nil {
			return p
		}
		for _, d := range subdirs {
			p := filepath.Join(exeDir, d, n)
			if fileExists(p) {
				return p
			}
		}
	}
	return ""
}
func phpPath() string {
	return findExe([]string{"php.exe", "php"}, []string{"php", filepath.Join("php", "bin")})
}
func phpVersion() string {
	p := phpPath()
	if p == "" {
		return ""
	}
	out, err := exec.Command(p, "-v").Output()
	if err != nil {
		return ""
	}
	return strings.TrimSpace(strings.Split(string(out), "\n")[0])
}
func mysqlPath() string {
	return findExe([]string{"mysqld.exe", "mysqld", "mariadbd.exe", "mariadbd"},
		[]string{filepath.Join("mysql", "bin"), filepath.Join("mariadb", "bin"), "mysql"})
}
func dirSize(root string) int64 {
	var total int64
	filepath.Walk(root, func(_ string, info os.FileInfo, err error) error {
		if err == nil && !info.IsDir() {
			total += info.Size()
		}
		return nil
	})
	return total
}
func humanSize(n int64) string {
	switch {
	case n >= 1<<30:
		return fmt.Sprintf("%.2f GB", float64(n)/(1<<30))
	case n >= 1<<20:
		return fmt.Sprintf("%.1f MB", float64(n)/(1<<20))
	case n >= 1<<10:
		return fmt.Sprintf("%.0f KB", float64(n)/(1<<10))
	default:
		return fmt.Sprintf("%d B", n)
	}
}
func sqliteFiles(root string) []map[string]any {
	var out []map[string]any
	filepath.Walk(root, func(p string, info os.FileInfo, err error) error {
		if err != nil || info.IsDir() {
			return nil
		}
		low := strings.ToLower(info.Name())
		if strings.HasSuffix(low, ".db") || strings.HasSuffix(low, ".sqlite") || strings.HasSuffix(low, ".sqlite3") {
			rel, _ := filepath.Rel(root, p)
			out = append(out, map[string]any{"file": rel, "size": humanSize(info.Size())})
		}
		return nil
	})
	if out == nil {
		out = []map[string]any{}
	}
	return out
}

func state(w http.ResponseWriter, r *http.Request) {
	mu.Lock()
	sites := make([]map[string]any, 0, len(cfg.Sites))
	for _, s := range cfg.Sites {
		rs := running[s.Name]
		m := map[string]any{
			"name": s.Name, "port": s.Port, "domain": s.Domain,
			"autoStart": s.AutoStart, "visits": s.Visits, "createdAt": s.CreatedAt,
			"running": rs != nil, "hasAccessPass": s.AccessPass != "",
			"hasCFToken": s.CFToken != "",
			"local":      fmt.Sprintf("http://127.0.0.1:%d", s.Port),
			"lan":        fmt.Sprintf("http://%s:%d", lanIP(), s.Port),
			"isPHP":      fileExists(filepath.Join(siteRoot(s.Name), "index.php")),
			"size":       humanSize(dirSize(siteRoot(s.Name))),
			"sqlite":     sqliteFiles(siteRoot(s.Name)),
		}
		if rs != nil {
			m["uptimeMin"] = int(time.Since(rs.startedAt).Minutes())
			m["tunnelURL"] = rs.tunnelURL
			m["tunnelOn"] = rs.tunnelOn
			m["tunnelChannel"] = rs.tunnelChannel
			m["tunnelLatencyMs"] = rs.tunnelLatency
			m["tunnelRetries"] = rs.tunnelRetries
		}
		sites = append(sites, m)
	}
	mysqlRunning := mysqlCmd != nil && mysqlCmd.Process != nil
	mu.Unlock()
	var ms runtime.MemStats
	runtime.ReadMemStats(&ms)
	json.NewEncoder(w).Encode(map[string]any{
		"version": version, "sites": sites,
		"php": phpPath() != "", "phpVersion": phpVersion(),
		"mysql": mysqlPath() != "", "mysqlRunning": mysqlRunning,
		"wechatQR":  fileExists(filepath.Join(dataDir, "pay", "wechat.img")),
		"alipayQR":  fileExists(filepath.Join(dataDir, "pay", "alipay.img")),
		"dataSize":  humanSize(dirSize(dataDir)),
		"memMB":     ms.Alloc >> 20,
		"uptimeMin": int(time.Since(startAt).Minutes()),
		"lanIP":     lanIP(),
		"hasAdmin":  cfg.AdminHash != "",
		"ssh":       findExe([]string{"ssh.exe", "ssh"}, nil) != "",
	})
}
func getLogs(w http.ResponseWriter, r *http.Request) {
	mu.Lock()
	defer mu.Unlock()
	if logs == nil {
		json.NewEncoder(w).Encode([]string{})
		return
	}
	json.NewEncoder(w).Encode(logs)
}

func safeName(n string) string {
	n = filepath.Base(strings.TrimSpace(n))
	n = strings.Map(func(c rune) rune {
		if strings.ContainsRune(`/\:*?"<>|`, c) {
			return '_'
		}
		return c
	}, n)
	if n == "" || n == "." {
		n = "site"
	}
	return n
}
func unzipTo(zipPath, dest string) error {
	zr, err := zip.OpenReader(zipPath)
	if err != nil {
		return fmt.Errorf("zip 打不开")
	}
	defer zr.Close()
	prefix := ""
	if len(zr.File) > 0 {
		first := strings.Split(zr.File[0].Name, "/")[0]
		all := true
		for _, zf := range zr.File {
			if !strings.HasPrefix(zf.Name, first+"/") {
				all = false
			}
		}
		if all && first != "" {
			prefix = first + "/"
		}
	}
	os.RemoveAll(dest)
	os.MkdirAll(dest, 0755)
	for _, zf := range zr.File {
		rel := strings.TrimPrefix(zf.Name, prefix)
		if rel == "" {
			continue
		}
		target := filepath.Join(dest, filepath.FromSlash(rel))
		if !strings.HasPrefix(target, dest+string(os.PathSeparator)) && target != dest {
			continue
		}
		if zf.FileInfo().IsDir() {
			os.MkdirAll(target, 0755)
			continue
		}
		os.MkdirAll(filepath.Dir(target), 0755)
		rc, err := zf.Open()
		if err != nil {
			continue
		}
		o, err := os.Create(target)
		if err == nil {
			io.Copy(o, rc)
			o.Close()
		}
		rc.Close()
	}
	return nil
}
func upload(w http.ResponseWriter, r *http.Request) {
	r.ParseMultipartForm(64 << 20)
	f, h, err := r.FormFile("zip")
	if err != nil {
		http.Error(w, "请选择源码 zip", 400)
		return
	}
	defer f.Close()
	name := r.FormValue("name")
	if name == "" {
		name = strings.TrimSuffix(filepath.Base(h.Filename), filepath.Ext(h.Filename))
	}
	name = safeName(name)
	tmp := filepath.Join(dataDir, "upload.zip")
	out, _ := os.Create(tmp)
	io.Copy(out, f)
	out.Close()
	stopSiteByName(name)
	if err := unzipTo(tmp, siteRoot(name)); err != nil {
		http.Error(w, err.Error(), 400)
		return
	}
	mu.Lock()
	if findSite(name) == nil {
		port := 8080
		for _, s := range cfg.Sites {
			if s.Port >= port {
				port = s.Port + 1
			}
		}
		cfg.Sites = append(cfg.Sites, Site{Name: name, Port: port, CreatedAt: time.Now().Format("2006-01-02 15:04")})
	}
	saveCfg()
	mu.Unlock()
	addLog("部署网站：" + name)
	fmt.Fprint(w, "部署成功："+name+"，点启动即可")
}
func deleteSite(w http.ResponseWriter, r *http.Request) {
	name := r.URL.Query().Get("site")
	stopSiteByName(name)
	mu.Lock()
	var kept []Site
	for _, s := range cfg.Sites {
		if s.Name != name {
			kept = append(kept, s)
		}
	}
	cfg.Sites = kept
	saveCfg()
	mu.Unlock()
	os.RemoveAll(siteRoot(name))
	addLog("删除网站：" + name)
	fmt.Fprint(w, "已删除 "+name)
}
func siteSettings(w http.ResponseWriter, r *http.Request) {
	name := r.FormValue("site")
	mu.Lock()
	s := findSite(name)
	if s == nil {
		mu.Unlock()
		http.Error(w, "网站不存在", 404)
		return
	}
	if v := r.FormValue("port"); v != "" {
		if n, e := strconv.Atoi(v); e == nil && n > 0 && n < 65536 {
			s.Port = n
		}
	}
	s.Domain = strings.TrimSpace(r.FormValue("domain"))
	if v := r.FormValue("cfToken"); v != "" {
		s.CFToken = strings.TrimSpace(v)
	}
	if r.FormValue("clearCFToken") == "1" {
		s.CFToken = ""
	}
	s.AccessPass = r.FormValue("accessPass")
	s.AutoStart = r.FormValue("autoStart") == "1"
	saveCfg()
	mu.Unlock()
	addLog("更新网站设置：" + name)
	fmt.Fprint(w, "设置已保存（端口/访问密码重启网站生效）")
}

func startSite(w http.ResponseWriter, r *http.Request) {
	name := r.URL.Query().Get("site")
	if err := startSiteByName(name); err != nil {
		http.Error(w, err.Error(), 400)
		return
	}
	mu.Lock()
	s := findSite(name)
	port := 0
	if s != nil {
		port = s.Port
	}
	mu.Unlock()
	fmt.Fprintf(w, "已启动，局域网网址 http://%s:%d", lanIP(), port)
}
func startSiteByName(name string) error {
	mu.Lock()
	s := findSite(name)
	if s == nil {
		mu.Unlock()
		return fmt.Errorf("先上传源码 zip")
	}
	site := *s
	mu.Unlock()
	stopSiteByName(name)
	root := siteRoot(name)
	var handler http.Handler
	var phpCmd *exec.Cmd
	if fileExists(filepath.Join(root, "index.php")) {
		pp := phpPath()
		if pp == "" {
			return fmt.Errorf("这是 PHP 网站，但电脑没检测到 PHP：把 php 文件夹放到程序旁边（php/php.exe）或安装 PHP 后再启动")
		}
		phpPort := site.Port + 10000
		phpCmd = exec.Command(pp, "-S", fmt.Sprintf("127.0.0.1:%d", phpPort), "-t", root)
		phpCmd.Dir = root
		if err := phpCmd.Start(); err != nil {
			return fmt.Errorf("PHP 启动失败：%v", err)
		}
		ok := false
		for i := 0; i < 30; i++ {
			time.Sleep(200 * time.Millisecond)
			c, err := net.DialTimeout("tcp", fmt.Sprintf("127.0.0.1:%d", phpPort), 300*time.Millisecond)
			if err == nil {
				c.Close()
				ok = true
				break
			}
		}
		if !ok {
			phpCmd.Process.Kill()
			return fmt.Errorf("PHP 没起来，检查 php 文件夹是否完整")
		}
		u, _ := url.Parse(fmt.Sprintf("http://127.0.0.1:%d", phpPort))
		proxy := httputil.NewSingleHostReverseProxy(u)
		proxy.Transport = &http.Transport{
			Proxy: nil, MaxIdleConns: 100, MaxIdleConnsPerHost: 32,
			IdleConnTimeout: 90 * time.Second, DialContext: (&net.Dialer{Timeout: 5 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
			TLSHandshakeTimeout: 5 * time.Second, ExpectContinueTimeout: time.Second,
		}
		handler = proxy
	} else {
		handler = http.FileServer(http.Dir(root))
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/__pay/", func(w http.ResponseWriter, r *http.Request) {
		kind := strings.TrimPrefix(r.URL.Path, "/__pay/")
		if kind != "wechat" && kind != "alipay" {
			http.NotFound(w, r)
			return
		}
		p := filepath.Join(dataDir, "pay", kind+".img")
		if !fileExists(p) {
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			fmt.Fprint(w, "还没上传收款码，请在管理界面收款页上传")
			return
		}
		http.ServeFile(w, r, p)
	})
	mux.Handle("/", handler)
	wrapped := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		if cur := findSite(name); cur != nil {
			if r.Header.Get("X-PhoneServer-Health") != "1" {
				cur.Visits++
			}
			if cur.Visits%20 == 0 {
				saveCfg()
			}
			if cur.AccessPass != "" && !strings.HasPrefix(r.URL.Path, "/__pay/") {
				c, _ := r.Cookie("ps_access_" + name)
				if r.URL.Query().Get("pass") == cur.AccessPass {
					http.SetCookie(w, &http.Cookie{Name: "ps_access_" + name, Value: hashPass(cur.AccessPass), Path: "/"})
				} else if c == nil || c.Value != hashPass(cur.AccessPass) {
					mu.Unlock()
					w.Header().Set("Content-Type", "text/html; charset=utf-8")
					fmt.Fprint(w, `<!doctype html><meta charset="utf-8"><body style="font-family:sans-serif;text-align:center;padding:60px"><h3>这个网站设了访问密码</h3><form><input name="pass" type="password" placeholder="访问密码"><button>进入</button></form></body>`)
					return
				}
			}
		}
		mu.Unlock()
		compressCache(mux).ServeHTTP(w, r)
	})
	srv := &http.Server{Addr: fmt.Sprintf(":%d", site.Port), Handler: wrapped, ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 120 * time.Second, MaxHeaderBytes: 1 << 20}
	ln, err := net.Listen("tcp", srv.Addr)
	if err != nil {
		if phpCmd != nil && phpCmd.Process != nil {
			phpCmd.Process.Kill()
		}
		return fmt.Errorf("端口 %d 被占用，换个端口再启动", site.Port)
	}
	mu.Lock()
	running[name] = &runState{srv: srv, phpCmd: phpCmd, startedAt: time.Now()}
	mu.Unlock()
	go srv.Serve(ln)
	addLog(fmt.Sprintf("启动网站 %s（端口 %d）", name, site.Port))
	return nil
}
func stopSite(w http.ResponseWriter, r *http.Request) {
	stopSiteByName(r.URL.Query().Get("site"))
	fmt.Fprint(w, "已停止")
}
func stopSiteByName(name string) {
	mu.Lock()
	rs := running[name]
	delete(running, name)
	saveCfg()
	mu.Unlock()
	if rs == nil {
		return
	}
	rs.tunnelDesired = false
	rs.tunnelGen++
	if rs.tunnelCmd != nil && rs.tunnelCmd.Process != nil {
		rs.tunnelCmd.Process.Kill()
	}
	if rs.srv != nil {
		rs.srv.Close()
	}
	if rs.phpCmd != nil && rs.phpCmd.Process != nil {
		rs.phpCmd.Process.Kill()
	}
	addLog("停止网站：" + name)
}

func payQR(w http.ResponseWriter, r *http.Request) {
	kind := r.URL.Query().Get("kind")
	if kind != "wechat" && kind != "alipay" {
		http.Error(w, "类型不对", 400)
		return
	}
	r.ParseMultipartForm(32 << 20)
	f, _, err := r.FormFile("img")
	if err != nil {
		http.Error(w, "请选择收款码图片", 400)
		return
	}
	defer f.Close()
	out, _ := os.Create(filepath.Join(dataDir, "pay", kind+".img"))
	io.Copy(out, f)
	out.Close()
	addLog("保存收款码：" + kind)
	fmt.Fprint(w, "收款码已保存，顾客打开 网址/__pay/"+kind+" 即可看到")
}

var urlRe = regexp.MustCompile(`https://[A-Za-z0-9.\-]+\.[A-Za-z]{2,}(?::\d+)?`)

// ---- 外网通道：测速选最快 + 断线自动重连换通道 + 健康探活 ----
type tunnelChannel struct {
	name    string
	host    string
	port    int
	penalty int64 // 警告页通道罚分，尽量不用
	args    func(sitePort int) []string
}

func tunnelChannels() []tunnelChannel {
	common := []string{"-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile=/dev/null",
		"-o", "ServerAliveInterval=15", "-o", "ServerAliveCountMax=3",
		"-o", "ConnectTimeout=10", "-o", "TCPKeepAlive=yes", "-o", "ExitOnForwardFailure=yes",
		"-o", "Compression=yes", "-N"}
	join := func(extra ...string) []string { return append(append([]string{}, common...), extra...) }
	return []tunnelChannel{
		{name: "localhost.run", host: "localhost.run", port: 22, args: func(p int) []string {
			return join("-R", fmt.Sprintf("80:localhost:%d", p), "nokey@localhost.run")
		}},
		{name: "serveo", host: "serveo.net", port: 22, args: func(p int) []string {
			return join("-R", fmt.Sprintf("80:localhost:%d", p), "serveo.net")
		}},
		{name: "pinggy", host: "a.pinggy.io", port: 443, penalty: 3000, args: func(p int) []string {
			return join("-p", "443", "-R", fmt.Sprintf("0:localhost:%d", p), "a.pinggy.io")
		}},
	}
}

// probeChannels 并发测每个通道入口的连接延迟，返回按快慢排序的通道和延迟表
func probeChannels() ([]tunnelChannel, map[string]int64) {
	chs := tunnelChannels()
	lat := map[string]int64{}
	var wg sync.WaitGroup
	var lmu sync.Mutex
	for _, ch := range chs {
		wg.Add(1)
		go func(ch tunnelChannel) {
			defer wg.Done()
			start := time.Now()
			c, err := net.DialTimeout("tcp", net.JoinHostPort(ch.host, strconv.Itoa(ch.port)), 3*time.Second)
			ms := int64(9999)
			if err == nil {
				c.Close()
				ms = time.Since(start).Milliseconds()
			}
			lmu.Lock()
			lat[ch.name] = ms
			lmu.Unlock()
		}(ch)
	}
	wg.Wait()
	sort.Slice(chs, func(i, j int) bool {
		return lat[chs[i].name]+chs[i].penalty < lat[chs[j].name]+chs[j].penalty
	})
	return chs, lat
}

var healthClient = &http.Client{
	Timeout: 8 * time.Second,
	Transport: &http.Transport{
		MaxIdleConns: 10, MaxIdleConnsPerHost: 4, IdleConnTimeout: 90 * time.Second,
		DialContext: (&net.Dialer{Timeout: 5 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
	},
	CheckRedirect: func(req *http.Request, via []*http.Request) error { return http.ErrUseLastResponse },
}

func tunnelAlive(name string, rs *runState, gen int) bool {
	mu.Lock()
	defer mu.Unlock()
	return running[name] == rs && rs.tunnelDesired && rs.tunnelGen == gen
}

// runTunnelSupervisor 守护一条外网通道：断了自动重连，连续失败换通道，
// 网址出来后定时探活，探活连续失败判定通道已死并重连。
func runTunnelSupervisor(name string, rs *runState, gen int, ssh string, sitePort int, preferred string) {
	failures := map[string]int{}
	backoff := []time.Duration{time.Second, 2 * time.Second, 5 * time.Second, 10 * time.Second, 30 * time.Second}
	attempt := 0
	for tunnelAlive(name, rs, gen) {
		chs, lat := probeChannels()
		// 失败过的通道往后排；用户明确选的通道第一次优先
		sort.SliceStable(chs, func(i, j int) bool { return failures[chs[i].name] < failures[chs[j].name] })
		if attempt == 0 && preferred != "" && preferred != "auto" {
			for i, ch := range chs {
				if ch.name == preferred {
					chs = append([]tunnelChannel{ch}, append(chs[:i], chs[i+1:]...)...)
					break
				}
			}
		}
		ch := chs[0]
		if lat[ch.name] >= 9999 && attempt > 0 {
			addLog(name + " 外网通道入口都连不上，稍后自动重试")
		}
		cmd := exec.Command(ssh, ch.args(sitePort)...)
		stdout, err := cmd.StdoutPipe()
		if err != nil {
			failures[ch.name]++
			attempt++
			time.Sleep(backoff[min(attempt, len(backoff)-1)])
			continue
		}
		cmd.Stderr = cmd.Stdout
		if err := cmd.Start(); err != nil {
			failures[ch.name]++
			attempt++
			addLog(name + " 通道 " + ch.name + " 启动失败，自动换通道重试")
			time.Sleep(backoff[min(attempt, len(backoff)-1)])
			continue
		}
		mu.Lock()
		if running[name] == rs && rs.tunnelGen == gen {
			rs.tunnelCmd, rs.tunnelChannel, rs.tunnelURL = cmd, ch.name, ""
			if lat[ch.name] < 9999 {
				rs.tunnelLatency = lat[ch.name]
			}
		}
		mu.Unlock()
		addLog(fmt.Sprintf("%s 外网通道 %s 连接中（入口延迟 %d 毫秒）…", name, ch.name, lat[ch.name]))
		done := make(chan struct{})
		go func() { cmd.Wait(); close(done) }()
		go func() {
			sc := bufio.NewScanner(stdout)
			sc.Buffer(make([]byte, 1024*1024), 1024*1024)
			for sc.Scan() {
				line := sc.Text()
				if u := urlRe.FindString(line); u != "" &&
					!strings.Contains(u, "localhost.run/docs") && !strings.Contains(u, "pinggy.io/docs") &&
					!strings.Contains(u, "serveo.net/docs") {
					mu.Lock()
					if running[name] == rs && rs.tunnelGen == gen && rs.tunnelURL != u {
						rs.tunnelURL = u
						mu.Unlock()
						addLog(name + " 外网网址（" + ch.name + "）：" + u)
					} else {
						mu.Unlock()
					}
				}
			}
		}()
		// 等网址 + 健康探活；进程退出或探活判定已死则跳出重连
		healthFails := 0
		urlDeadline := time.Now().Add(45 * time.Second)
		ticker := time.NewTicker(20 * time.Second)
		dead := false
		for !dead {
			select {
			case <-done:
				dead = true
			case <-ticker.C:
				if !tunnelAlive(name, rs, gen) {
					cmd.Process.Kill()
					ticker.Stop()
					return
				}
				mu.Lock()
				u := rs.tunnelURL
				mu.Unlock()
				if u == "" {
					if time.Now().After(urlDeadline) {
						addLog(name + " 通道 " + ch.name + " 长时间没给网址，换通道重试")
						cmd.Process.Kill()
						dead = true
					}
					continue
				}
				start := time.Now()
				req, _ := http.NewRequest("HEAD", u+"/", nil)
				req.Header.Set("X-PhoneServer-Health", "1")
				req.Header.Set("X-Pinggy-No-Screen", "true")
				resp, err := healthClient.Do(req)
				if err == nil {
					io.Copy(io.Discard, resp.Body)
					resp.Body.Close()
				}
				if err != nil || resp.StatusCode >= 502 {
					healthFails++
					if healthFails >= 2 {
						addLog(name + " 外网通道探活失败，自动重连换通道")
						cmd.Process.Kill()
						dead = true
					}
				} else {
					healthFails = 0
					mu.Lock()
					if running[name] == rs && rs.tunnelGen == gen {
						rs.tunnelLatency = time.Since(start).Milliseconds()
					}
					mu.Unlock()
				}
			}
		}
		ticker.Stop()
		<-done
		if !tunnelAlive(name, rs, gen) {
			return
		}
		failures[ch.name]++
		attempt++
		mu.Lock()
		if running[name] == rs && rs.tunnelGen == gen {
			rs.tunnelURL = ""
			rs.tunnelRetries++
		}
		mu.Unlock()
		wait := backoff[min(attempt, len(backoff)-1)]
		addLog(fmt.Sprintf("%s 外网通道已断开，%d 秒后自动重连（第 %d 次）", name, int(wait.Seconds()), attempt))
		for slept := time.Duration(0); slept < wait; slept += 500 * time.Millisecond {
			if !tunnelAlive(name, rs, gen) {
				return
			}
			time.Sleep(500 * time.Millisecond)
		}
	}
}

func tunnel(w http.ResponseWriter, r *http.Request) {
	name := r.URL.Query().Get("site")
	action := r.URL.Query().Get("action")
	channel := r.URL.Query().Get("channel")
	if channel == "" {
		channel = "auto"
	}
	mu.Lock()
	rs := running[name]
	s := findSite(name)
	var port int
	if s != nil {
		port = s.Port
	}
	mu.Unlock()
	if rs == nil || s == nil {
		http.Error(w, "先启动网站再开外网通道", 400)
		return
	}
	if action == "off" {
		mu.Lock()
		rs.tunnelDesired = false
		rs.tunnelGen++
		if rs.tunnelCmd != nil && rs.tunnelCmd.Process != nil {
			rs.tunnelCmd.Process.Kill()
		}
		rs.tunnelCmd, rs.tunnelURL, rs.tunnelOn, rs.tunnelChannel = nil, "", false, ""
		mu.Unlock()
		addLog(name + " 关闭外网通道")
		fmt.Fprint(w, "外网通道已关闭")
		return
	}
	ssh := findExe([]string{"ssh.exe", "ssh"}, nil)
	if ssh == "" {
		http.Error(w, "电脑没检测到 SSH 客户端：Windows 设置→应用→可选功能→添加 OpenSSH 客户端，再开通道", 400)
		return
	}
	mu.Lock()
	if rs.tunnelDesired {
		mu.Unlock()
		fmt.Fprint(w, "外网通道已在运行，断了会自动重连，看网站卡片的外网网址")
		return
	}
	rs.tunnelDesired, rs.tunnelOn, rs.tunnelURL, rs.tunnelRetries = true, true, "", 0
	rs.tunnelGen++
	gen := rs.tunnelGen
	mu.Unlock()
	addLog(name + " 开外网通道（自动测速选最快，断线自动重连换通道）")
	go runTunnelSupervisor(name, rs, gen, ssh, port, channel)
	fmt.Fprint(w, "通道启动中：自动测速选最快的通道，断了会自动重连换通道，稍等几秒在网站卡片看外网网址（免费通道网址每次会变）")
}

// ---- 压缩 + 静态缓存（外网打开更快）----
type gzipWriter struct {
	http.ResponseWriter
	gz      *gzip.Writer
	status  int
	decided bool
}

func (g *gzipWriter) WriteHeader(code int) {
	if g.decided {
		return
	}
	g.status = code
}
func (g *gzipWriter) Write(b []byte) (int, error) {
	if !g.decided {
		g.decided = true
		ct := g.Header().Get("Content-Type")
		if ct == "" {
			ct = http.DetectContentType(b)
		}
		if g.status == 200 && compressible(ct) && g.Header().Get("Content-Encoding") == "" {
			g.Header().Set("Content-Encoding", "gzip")
			g.Header().Add("Vary", "Accept-Encoding")
			g.Header().Del("Content-Length")
			g.ResponseWriter.WriteHeader(g.status)
			g.gz, _ = gzip.NewWriterLevel(g.ResponseWriter, gzip.BestSpeed)
		} else {
			g.ResponseWriter.WriteHeader(g.status)
		}
	}
	if g.gz != nil {
		return g.gz.Write(b)
	}
	return g.ResponseWriter.Write(b)
}
func (g *gzipWriter) close() {
	if !g.decided {
		g.ResponseWriter.WriteHeader(g.status)
	}
	if g.gz != nil {
		g.gz.Close()
	}
}

func compressible(ct string) bool {
	for _, p := range []string{"text/", "application/javascript", "application/json", "application/xml", "image/svg"} {
		if strings.HasPrefix(ct, p) {
			return true
		}
	}
	return false
}

func compressCache(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		low := strings.ToLower(r.URL.Path)
		for _, ext := range []string{".css", ".js", ".png", ".jpg", ".jpeg", ".gif", ".svg", ".ico", ".woff", ".woff2", ".webp"} {
			if strings.HasSuffix(low, ext) {
				w.Header().Set("Cache-Control", "public, max-age=86400")
				break
			}
		}
		if r.Method == "HEAD" || !strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") || r.Header.Get("Range") != "" {
			next.ServeHTTP(w, r)
			return
		}
		gw := &gzipWriter{ResponseWriter: w, status: 200}
		next.ServeHTTP(gw, r)
		gw.close()
	})
}

func publicIP() string {
	client := &http.Client{Timeout: 8 * time.Second}
	resp, err := client.Get("https://api.ipify.org")
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return strings.TrimSpace(string(b))
}
func cfAPI(token, method, path string, body any) (map[string]any, error) {
	var rd io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		rd = bytes.NewReader(b)
	}
	req, _ := http.NewRequest(method, "https://api.cloudflare.com/client/v4"+path, rd)
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "application/json")
	client := &http.Client{Timeout: 15 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	var out map[string]any
	json.NewDecoder(resp.Body).Decode(&out)
	if out["success"] != true {
		return out, fmt.Errorf("Cloudflare 返回失败：%v", out["errors"])
	}
	return out, nil
}
func domainSync(w http.ResponseWriter, r *http.Request) {
	name := r.URL.Query().Get("site")
	mu.Lock()
	s := findSite(name)
	var domain, token string
	port := 0
	if s != nil {
		domain, token, port = s.Domain, s.CFToken, s.Port
	}
	mu.Unlock()
	if domain == "" || token == "" {
		http.Error(w, "先在网站设置里填固定域名和 Cloudflare 令牌", 400)
		return
	}
	ip := publicIP()
	if ip == "" {
		http.Error(w, "取不到公网 IP，检查网络", 500)
		return
	}
	parts := strings.Split(domain, ".")
	zoneName := domain
	if len(parts) > 2 {
		zoneName = strings.Join(parts[len(parts)-2:], ".")
	}
	zones, err := cfAPI(token, "GET", "/zones?name="+url.QueryEscape(zoneName), nil)
	if err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	zlist, _ := zones["result"].([]any)
	if len(zlist) == 0 {
		http.Error(w, "Cloudflare 里找不到域名 "+zoneName+"，确认域名已托管到 Cloudflare", 400)
		return
	}
	zoneID := zlist[0].(map[string]any)["id"].(string)
	recs, err := cfAPI(token, "GET", "/zones/"+zoneID+"/dns_records?type=A&name="+url.QueryEscape(domain), nil)
	if err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	rlist, _ := recs["result"].([]any)
	payload := map[string]any{"type": "A", "name": domain, "content": ip, "ttl": 120, "proxied": false}
	if len(rlist) > 0 {
		id := rlist[0].(map[string]any)["id"].(string)
		_, err = cfAPI(token, "PUT", "/zones/"+zoneID+"/dns_records/"+id, payload)
	} else {
		_, err = cfAPI(token, "POST", "/zones/"+zoneID+"/dns_records", payload)
	}
	if err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	addLog(fmt.Sprintf("域名 %s 已同步到公网 IP %s", domain, ip))
	fmt.Fprintf(w, "域名 %s 已指向本机公网 IP %s。还需路由器把 %d 端口映射到本机，顾客用 http://%s:%d 打开（映射 80 则不用带端口）", domain, ip, port, domain, port)
}

func mysqlCtl(w http.ResponseWriter, r *http.Request) {
	if r.URL.Query().Get("action") == "stop" {
		mu.Lock()
		if mysqlCmd != nil && mysqlCmd.Process != nil {
			mysqlCmd.Process.Kill()
		}
		mysqlCmd = nil
		mu.Unlock()
		addLog("停止 MySQL/MariaDB")
		fmt.Fprint(w, "数据库已停止")
		return
	}
	p := mysqlPath()
	if p == "" {
		http.Error(w, "没检测到 MySQL/MariaDB：把 mariadb 文件夹放到程序旁边（mariadb/bin/mariadbd.exe）或安装 MariaDB。SQLite 不用装，随网站文件走，网站卡片里能看到", 400)
		return
	}
	data := filepath.Join(dataDir, "mysql-data")
	os.MkdirAll(data, 0755)
	cmd := exec.Command(p, "--datadir="+data, "--port=3306", "--bind-address=127.0.0.1")
	if err := cmd.Start(); err != nil {
		http.Error(w, "数据库启动失败："+err.Error(), 500)
		return
	}
	mu.Lock()
	mysqlCmd = cmd
	mu.Unlock()
	go cmd.Wait()
	addLog("启动 MySQL/MariaDB（127.0.0.1:3306）")
	fmt.Fprint(w, "数据库启动中：127.0.0.1:3306，数据在 PhoneServerData/mysql-data。首次需按 MariaDB 说明初始化（mariadb-install-db）")
}

func zipDir(w io.Writer, root string) error {
	zw := zip.NewWriter(w)
	defer zw.Close()
	return filepath.Walk(root, func(p string, info os.FileInfo, err error) error {
		if err != nil || info.IsDir() {
			return nil
		}
		rel, _ := filepath.Rel(root, p)
		fw, err := zw.Create(filepath.ToSlash(rel))
		if err != nil {
			return err
		}
		f, err := os.Open(p)
		if err != nil {
			return nil
		}
		io.Copy(fw, f)
		f.Close()
		return nil
	})
}
func backupSite(w http.ResponseWriter, r *http.Request) {
	name := r.URL.Query().Get("site")
	if findSite(name) == nil {
		http.Error(w, "网站不存在", 404)
		return
	}
	w.Header().Set("Content-Type", "application/zip")
	w.Header().Set("Content-Disposition", "attachment; filename="+name+"-backup.zip")
	zipDir(w, siteRoot(name))
	addLog("导出整站备份：" + name)
}
func deriveKey(pass string, salt []byte) []byte {
	buf := make([]byte, 0, len(salt)+len(pass))
	buf = append(buf, salt...)
	buf = append(buf, []byte(pass)...)
	h := sha256.Sum256(buf)
	for i := 0; i < 100000; i++ {
		h = sha256.Sum256(h[:])
	}
	return h[:]
}
func exportAll(w http.ResponseWriter, r *http.Request) {
	pass := r.FormValue("password")
	var buf bytes.Buffer
	zw := zip.NewWriter(&buf)
	for _, item := range []struct{ src, prefix string }{
		{filepath.Join(dataDir, "pay"), "pay"},
		{filepath.Join(dataDir, "sites"), "sites"},
	} {
		filepath.Walk(item.src, func(p string, info os.FileInfo, err error) error {
			if err != nil || info.IsDir() {
				return nil
			}
			rel, _ := filepath.Rel(item.src, p)
			fw, _ := zw.Create(filepath.ToSlash(filepath.Join(item.prefix, rel)))
			f, e := os.Open(p)
			if e == nil {
				io.Copy(fw, f)
				f.Close()
			}
			return nil
		})
	}
	if b, e := os.ReadFile(cfgPath()); e == nil {
		fw, _ := zw.Create("config.json")
		fw.Write(b)
	}
	zw.Close()
	data := buf.Bytes()
	filename := "phoneserver-move.zip"
	if pass != "" {
		salt := make([]byte, 16)
		rand.Read(salt)
		block, _ := aes.NewCipher(deriveKey(pass, salt))
		gcm, _ := cipher.NewGCM(block)
		nonce := make([]byte, gcm.NonceSize())
		rand.Read(nonce)
		enc := gcm.Seal(nil, nonce, data, nil)
		data = append(append(append([]byte("PSMOVE1"), salt...), nonce...), enc...)
		filename = "phoneserver-move.psmove"
	}
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Disposition", "attachment; filename="+filename)
	w.Write(data)
	addLog("导出搬家包（全部网站+设置+收款码）")
}
func importAll(w http.ResponseWriter, r *http.Request) {
	r.ParseMultipartForm(64 << 20)
	f, _, err := r.FormFile("pack")
	if err != nil {
		http.Error(w, "请选择搬家包", 400)
		return
	}
	defer f.Close()
	data, _ := io.ReadAll(f)
	pass := r.FormValue("password")
	if bytes.HasPrefix(data, []byte("PSMOVE1")) {
		if pass == "" {
			http.Error(w, "这是加密搬家包，请输入搬家密码", 400)
			return
		}
		rest := data[7:]
		if len(rest) < 28 {
			http.Error(w, "搬家包损坏", 400)
			return
		}
		salt, nonce, enc := rest[:16], rest[16:28], rest[28:]
		block, _ := aes.NewCipher(deriveKey(pass, salt))
		gcm, _ := cipher.NewGCM(block)
		plain, err := gcm.Open(nil, nonce, enc, nil)
		if err != nil {
			http.Error(w, "密码不对或搬家包损坏，现有数据没动", 400)
			return
		}
		data = plain
	}
	tmp := filepath.Join(dataDir, "import.zip")
	os.WriteFile(tmp, data, 0644)
	zr, err := zip.OpenReader(tmp)
	if err != nil {
		http.Error(w, "搬家包打不开（不是 zip 或密码不对）", 400)
		return
	}
	defer zr.Close()
	mu.Lock()
	names := []string{}
	for n := range running {
		names = append(names, n)
	}
	mu.Unlock()
	for _, n := range names {
		stopSiteByName(n)
	}
	count := 0
	for _, zf := range zr.File {
		if zf.FileInfo().IsDir() {
			continue
		}
		target := filepath.Join(dataDir, filepath.FromSlash(zf.Name))
		if !strings.HasPrefix(target, dataDir+string(os.PathSeparator)) {
			continue
		}
		os.MkdirAll(filepath.Dir(target), 0755)
		rc, _ := zf.Open()
		o, e := os.Create(target)
		if e == nil {
			io.Copy(o, rc)
			o.Close()
			count++
		}
		rc.Close()
	}
	loadCfg()
	migrateOld()
	addLog("导入搬家包完成")
	fmt.Fprintf(w, "搬家完成，恢复 %d 个文件、%d 个网站，点启动即可", count, len(cfg.Sites))
}

func ui(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	fmt.Fprint(w, page)
}
