import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.HistoryCore;
import com.phoneserver.app.core.VisitStatsCore;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;

/** v6.8.0 audit fix #19: traffic analysis counted the owner's
 * local previews as external visitors, and the 7-day window
 * was truncated by the 2000-line mixed history cap. */
public class TestV673 {
 static int passed, failed;
 static void check(String n, boolean ok){ if(ok)passed++; else {failed++;System.out.println("FAIL: "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  long now = 1_800_000_000_000L; // fixed, minute-aligned-ish
  now = now - (now % 60_000L);
  long h = 3600_000L, d = 24 * h;

  // history split: local previews are not external visitors
  List<String> history = Arrays.asList(
      HistoryCore.format(now - 1000, HistoryCore.VISIT, "外部访问 GET / -> 200"),
      HistoryCore.format(now - 2000, HistoryCore.VISIT, "本机打开 GET / -> 200"),
      HistoryCore.format(now - 3 * d, HistoryCore.VISIT, "外部访问 GET / -> 200"),
      HistoryCore.format(now - 3 * d, HistoryCore.VISIT, "本机打开 GET /admin -> 200"),
      HistoryCore.format(now - 8 * d, HistoryCore.VISIT, "外部访问 GET / -> 200"),
      HistoryCore.format(now - 1000, HistoryCore.ANOMALY, "通道失败"));
  CapabilityCore.Traffic t = CapabilityCore.traffic(history, now);
  check("external excludes local (24h)", t.visits24h == 1);
  check("external excludes local (7d)", t.visits7d == 2);
  check("local split out (24h/7d)", t.local24h == 1 && t.local7d == 2);
  check("anomaly still counted", t.anomaly24h == 1);
  check("countVisitsSince external", HistoryCore.countVisitsSince(
      history, now - d, true) == 1);
  check("legacy unmarked visit stays external",
      HistoryCore.countVisitsSince(Arrays.asList(
          HistoryCore.format(now - 1000, HistoryCore.VISIT,
              "GET / -> 200")), now - d, true) == 1);

  // rolling buckets: windows split external/local, 7d exact
  VisitStatsCore.Counter c = new VisitStatsCore.Counter();
  String today = VisitStatsCore.dayString(now, TimeZone.getDefault());
  c.addAt(3, today, today, true, now - 30 * 60_000L);
  c.addAt(2, today, today, false, now - 30 * 60_000L);
  c.addAt(5, "2000-01-01", today, true, now - 3 * d);
  c.addAt(7, "2000-01-01", today, true, now - 8 * d);
  long[] w = c.rollingWindows(now);
  check("bucket external 1h/24h/7d", w[0] == 3 && w[1] == 3 && w[2] == 8);
  check("bucket local split", w[3] == 2 && w[4] == 2 && w[5] == 2);
  check("old event does not inflate today",
      c.todayExternalOn(today) == 3 && c.totalExternal() == 15);

  // 7d survives far beyond the 2000-line history cap: buckets
  // aggregate, so 5000 visits in one minute are one entry and
  // the full count is still there after serialize/parse.
  VisitStatsCore.Counter busy = new VisitStatsCore.Counter();
  for (int i = 0; i < 5000; i++) {
    busy.addAt(1, "2000-01-01", today, true, now - 6 * d);
  }
  VisitStatsCore.Counter rt = VisitStatsCore.Counter.parse(
      busy.serialize());
  check("5000 visits 6d ago still in 7d window",
      rt.rollingWindows(now)[2] == 5000);
  check("buckets persist seeded flag", rt.bucketsSeeded());

  // one-time seed from capped history, never twice, no totals
  VisitStatsCore.Counter seeded = new VisitStatsCore.Counter();
  int n = seeded.seedBucketsFromHistory(history, now);
  check("seed counts in-window visits only", n == 4);
  check("seed windows split", seeded.rollingWindows(now)[2] == 2
      && seeded.rollingWindows(now)[5] == 2);
  check("seed does not touch totals", seeded.total() == 0);
  check("second seed is a no-op",
      seeded.seedBucketsFromHistory(history, now) == 0
      && seeded.rollingWindows(now)[2] == 2);
  VisitStatsCore.Counter seededRt = VisitStatsCore.Counter.parse(
      seeded.serialize());
  check("seeded buckets survive round trip",
      seededRt.rollingWindows(now)[2] == 2
      && seededRt.seedBucketsFromHistory(history, now) == 0);

  // pruning: buckets older than 7d drop out of the window
  VisitStatsCore.Counter old = new VisitStatsCore.Counter();
  old.addAt(4, "2000-01-01", today, true, now - 6 * d);
  check("6d old counted", old.rollingWindows(now)[2] == 4);
  check("8d later pruned", old.rollingWindows(now + 2 * d)[2] == 0);

  // engine access-log real event time
  String[] req = VisitStatsCore.parseAccessLogLine(
      "1.2.3.4 - - [29/Dec/2026:10:00:00 +0800] "
      + "\"GET / HTTP/1.1\" 200 123 \"-\" \"Mozilla\"");
  check("access log date captured",
      req != null && req.length > 5
      && "29/Dec/2026:10:00:00 +0800".equals(req[5]));
  long at = VisitStatsCore.parseAccessLogTimeMs(req[5]);
  check("access log time parses to that day",
      "2026-12-29".equals(VisitStatsCore.dayString(at,
          TimeZone.getTimeZone("Asia/Shanghai"))));
  check("junk log date rejected",
      VisitStatsCore.parseAccessLogTimeMs("garbage") == -1
      && VisitStatsCore.parseAccessLogTimeMs("") == -1);

  // wiring: UI reads buckets, AI count external-only
  String capUi = read("app/src/main/java/com/phoneserver/app/CapabilityUi.java");
  check("traffic card uses rolling buckets + local split",
      capUi.contains("VisitStats.rollingTraffic")
      && capUi.contains("本机打开（不算外部访客）")
      && capUi.contains("不受记录条数限制"));
  String mon = read("app/src/main/java/com/phoneserver/app/MonitorCenterUi.java");
  check("monitor trend uses rolling buckets",
      mon.contains("VisitStats.rollingTraffic")
      && mon.contains("本机打开另计"));
  String stats = read("app/src/main/java/com/phoneserver/app/VisitStats.java");
  check("seed + real-time engine visits wired",
      stats.contains("seedBucketsFromHistory")
      && stats.contains("parseAccessLogTimeMs")
      && stats.contains("rollingTraffic"));
  String ai = read("app/src/main/java/com/phoneserver/app/AiButlerUi.java");
  check("ai visits external only", ai.contains("countVisitsSince"));

  String manifest = read("app/src/main/AndroidManifest.xml");
  check("version 6.8.0/141", manifest.contains("versionName=\"6.8.0\"")
      && manifest.contains("versionCode=\"143\""));
  System.out.println("TestV673: " + passed + " passed, " + failed + " failed");
  if (failed > 0) System.exit(1);
 }
}
