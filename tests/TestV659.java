import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.WebAdminCore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
/** v6.5.9 audit fix #5: Web-admin 退出登录 was broken. The
 *  dashboard form posts to /logout, but the app layer had no
 *  such route, so it fell through to the dashboard and the
 *  session was never revoked. Now POST /logout revokes the
 *  server-side session and clears the cookie. Public remote
 *  management stays honestly 规划中 (loopback only). */
public class TestV659 {
    static int passed, failed;
    static void check(String n, boolean ok){ if(ok)passed++; else{failed++;System.out.println("FAIL: "+n);} }
    static String read(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),StandardCharsets.UTF_8);}
    public static void main(String[] a)throws Exception{
        String manifest=read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130",manifest.contains("versionName=\"6.8.6\"")&&manifest.contains("versionCode=\"149\""));

        // Only the real form request counts as logout.
        check("post logout",WebAdminCore.isLogoutRequest("POST","/logout"));
        check("post logout query",WebAdminCore.isLogoutRequest("POST","/logout?from=dashboard"));
        check("get not logout",!WebAdminCore.isLogoutRequest("GET","/logout"));
        check("lookalike not logout",!WebAdminCore.isLogoutRequest("POST","/logoutx")
            && !WebAdminCore.isLogoutRequest("POST","/api/logout")
            && !WebAdminCore.isLogoutRequest("POST","/login"));
        check("null safe",!WebAdminCore.isLogoutRequest(null,"/logout")
            && !WebAdminCore.isLogoutRequest("POST",null));

        // Revoke really ends the session: the old cookie value
        // stops working even before its expiry.
        WebAdminCore.TokenManager tm=new WebAdminCore.TokenManager();
        long now=1_000_000L;
        String session=tm.issue(2*3600_000L,now);
        check("session live before logout",tm.check(session,now+1000)
            && tm.hasSession(now+1000));
        tm.revoke();
        check("session dead after logout",!tm.check(session,now+2000)
            && !tm.hasSession(now+2000));

        // Browser cookie is cleared, same name/path/flags.
        String clear=WebAdminCore.clearSessionCookie();
        check("clear cookie",clear.startsWith(WebAdminCore.SESSION_COOKIE+"=;")
            && clear.contains("Path=/") && clear.contains("HttpOnly")
            && clear.contains("SameSite=Strict") && clear.contains("Max-Age=0"));

        // Dashboard still offers the form that posts here.
        WebAdminCore.Status s=new WebAdminCore.Status();
        check("dashboard logout form",WebAdminCore.renderDashboard(s)
            .contains("<form method=\"post\" action=\"/logout\">"));

        // Wiring: app layer routes logout, revokes only an
        // authenticated session, clears cookie, redirects to /.
        String v2=read("app/src/main/java/com/phoneserver/app/V2Manager.java");
        check("route wired",v2.contains("WebAdminCore.isLogoutRequest(method, path)"));
        check("revoke wired",v2.contains("if (authed) webSessions.revoke();"));
        check("clear+redirect wired",v2.contains("WebAdminCore.clearSessionCookie()")
            && v2.contains("\"Location: /\\r\\nSet-Cookie: \""));
        // Logout is handled before the unauthenticated branch,
        // so it can clear a stale cookie too.
        check("logout before unauth",v2.indexOf("isLogoutRequest(method, path)")
            < v2.indexOf("if (!authed) {",v2.indexOf("isLogoutRequest(method, path)")));
        // Still loopback-only; public remote stays 规划中, honest.
        check("loopback only kept",v2.contains("WebAdminCore.isLoopback(")
            && v2.contains("InetAddress.getByName(\"127.0.0.1\")"));
        check("remote status honest",CapabilityCore.ITEM_STATUS[3]
            .contains("本机管理已实现") && CapabilityCore.ITEM_STATUS[3].contains("公网远程规划中"));
        String ui=read("app/src/main/java/com/phoneserver/app/CapabilityUi.java");
        check("remote card honest",ui.contains("公网远程管理规划中")
            && ui.contains("不做假入口"));

        System.out.println("TestV659 passed="+passed+" failed="+failed);
        if(failed>0)System.exit(1);
    }
}
