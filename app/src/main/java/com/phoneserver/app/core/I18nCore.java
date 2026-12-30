package com.phoneserver.app.core;
import java.util.HashMap; import java.util.Map;
/** v6.2 i18n: zh / en / zh-TW / ja. Exact-label dictionary applied
 * centrally in UiKit.clean/setTextIfChanged/toast, so every page,
 * dialog button and status label follows without per-page wiring.
 * Unknown strings fall back to the original (never blank). */
public final class I18nCore {
 public static final String[] CODES={"zh","en","zh-TW","ja"};
 public static final String[] LABELS={"简体中文","English","繁體中文","日本語"};
 private static volatile String current="zh";
 private static final Map<String,String[]> D=new HashMap<>();
 static{
  put("工作台","Home","工作台","ホーム");
  put("网站","Sites","網站","サイト");
  put("服务器","Server","伺服器","サーバー");
  put("AI管家","AI Butler","AI管家","AI執事");
  put("我的","Me","我的","マイ");
  put("启动","Start","啟動","起動");
  put("停止","Stop","停止","停止");
  put("重启","Restart","重啟","再起動");
  put("运行中","Running","運行中","稼働中");
  put("已停止","Stopped","已停止","停止中");
  put("启动中","Starting","啟動中","起動中");
  put("停止中","Stopping","停止中","停止処理中");
  put("启动失败","Start failed","啟動失敗","起動失敗");
  put("还没有网站","No site yet","還沒有網站","サイトなし");
  put("上传源码","Upload ZIP","上傳原始碼","ZIPをアップロード");
  put("打开网站","Open site","開啟網站","サイトを開く");
  put("开外网","Go public","開啟外網","公開する");
  put("关外网","Go private","關閉外網","公開停止");
  put("外观","Appearance","外觀","外観");
  put("主题","Theme","主題","テーマ");
  put("强调色","Accent","強調色","アクセント");
  put("语言","Language","語言","言語");
  put("设置","Settings","設定","設定");
  put("简体中文","简体中文","簡體中文","簡体字中国語");
  put("繁體中文","繁體中文","繁體中文","繁体字中国語");
  put("保存","Save","儲存","保存");
  put("取消","Cancel","取消","キャンセル");
  put("删除","Delete","刪除","削除");
  put("确认","Confirm","確認","確認");
  put("返回","Back","返回","戻る");
  put("数据库","Database","資料庫","データベース");
  put("域名","Domain","網域","ドメイン");
  put("备份","Backup","備份","バックアップ");
  put("备份恢复","Backup & restore","備份還原","バックアップと復元");
  put("文件","Files","檔案","ファイル");
  put("监控","Monitor","監控","監視");
  put("日志","Logs","日誌","ログ");
  put("安全","Security","安全","セキュリティ");
  put("帮助","Help","幫助","ヘルプ");
  put("关于","About","關於","概要");
  put("部署网站","Deploy site","部署網站","サイトを構築");
  put("检查网站","Check site","檢查網站","サイト確認");
  put("配置数据库","Database setup","設定資料庫","DB設定");
  put("配置域名","Domain setup","設定網域","ドメイン設定");
  put("修复问题","Fix issues","修復問題","問題を修復");
  put("备份网站","Backup site","備份網站","サイトをバックアップ");
  put("发送","Send","傳送","送信");
  put("清空","Clear","清空","クリア");
  put("分析源码","Analyze source","分析原始碼","ソース分析");
  put("部署计划","Deploy plan","部署計畫","構築プラン");
  put("授权执行","Approve & run","授權執行","承認して実行");
  put("AI 改源码","AI edit code","AI 改原始碼","AIでコード編集");
  put("外网已开","Public on","外網已開","公開中");
  put("外网未开","Public off","外網未開","非公開");
  put("网络较慢","Slow network","網路較慢","ネットワークが遅い");
  put("外网断开","Public offline","外網斷開","公開オフライン");
  put("高级设置","Advanced","進階設定","詳細設定");
  put("服务器高级设置","Server advanced","伺服器進階設定","サーバー詳細設定");
  put("更新设置","Update settings","更新設定","更新設定");
  put("检查更新","Check updates","檢查更新","更新を確認");
  put("当前版本","Version","目前版本","バージョン");
  put("新手引导","Guide","新手引導","ガイド");
  put("常见问题","FAQ","常見問題","よくある質問");
  put("轻量动画","Animations","輕量動畫","アニメーション");
  put("主题已切换。","Theme changed.","主題已切換。","テーマを変更しました。");
  put("语言已切换。","Language changed.","語言已切換。","言語を変更しました。");
  put("网站详情","Site details","網站詳情","サイト詳細");
  put("智能诊断","Diagnose","智慧診斷","診断");
  put("安全报告","Security report","安全報告","セキュリティ報告");
  put("巡检","Inspect","巡檢","点検");
  put("启动网站","Start site","啟動網站","サイト起動");
  put("停止网站","Stop site","停止網站","サイト停止");
  put("已启动","Started","已啟動","起動済み");
  put("公网没开起来","Public failed","公網沒開起來","公開に失敗");
  put("说明","About","說明","説明");
  put("展开","Expand","展開","展開");
  put("收起","Collapse","收起","閉じる");
  put("复制","Copy","複製","コピー");
  put("分享","Share","分享","共有");
 }
 private static void put(String zh,String en,String tw,String ja){D.put(zh,new String[]{en,tw,ja});}
 private I18nCore(){}
 public static String current(){return current;}
 public static int indexOf(String code){for(int i=0;i<CODES.length;i++)if(CODES[i].equals(code))return i;return 0;}
 public static String fromSystem(String lang,String country){
   if(lang==null)return "zh";
   if(lang.startsWith("en"))return "en";
   if(lang.startsWith("ja"))return "ja";
   if(lang.startsWith("zh")&&country!=null&&(country.equals("TW")||country.equals("HK")||country.equals("MO")))return "zh-TW";
   return "zh";}
 public static void setCurrent(String code){current=CODES[indexOf(code)];}
 public static String t(String text){
   if(text==null||"zh".equals(current))return text;
   String[] v=D.get(text.trim());
   if(v==null)return text;
   int i=indexOf(current)-1;
   return i>=0&&i<v.length?v[i]:text;
 }
 public static int size(){return D.size();}
}
