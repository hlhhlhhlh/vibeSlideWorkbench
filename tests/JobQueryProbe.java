package studio.slidebranch;

import java.util.Arrays;
import java.util.Locale;

/** Compare real workbench SQL on a throwaway database. See docs/database-design.md. */
public final class JobQueryProbe {
    private static final String VIEW = "SELECT * FROM generation_job_details WHERE id=?";
    private static final String POLL = "SELECT * FROM generation_jobs WHERE status='queued' ORDER BY id LIMIT 1";
    private static final String SCAN = POLL.replace(" WHERE", " IGNORE INDEX (queued_jobs) WHERE");
    private static final int WARMUP = 20, ROUNDS = 5, SAMPLES = 51;

    public static void main(String[] args) throws Exception {
        System.out.printf("Java %s, %s %s, %d warmups per query, %d rounds of %d paired samples%n",
                System.getProperty("java.version"), System.getProperty("os.name"), System.getProperty("os.arch"),
                WARMUP, ROUNDS, SAMPLES);
        int count = args.length == 0 ? 100 : Integer.parseInt(args[0]);
        if (count < 10 || count > 10000 || count % 10 != 0) throw new IllegalArgumentException();
        try (var db = new Database()) {
                String schema = (String) db.one("SELECT DATABASE() AS db").get("db");
                if (!schema.matches("sb_test_[a-f0-9]+") || !db.rows("SELECT id FROM decks LIMIT 1").isEmpty())
                    throw new IllegalStateException("Use an empty test schema");
                db.execute("SET SESSION cte_max_recursion_depth=10001");
                populate(db, count);
                System.out.println(count + " tasks, " + db.one("SELECT VERSION() AS mysql_version"));
                // Original, first retry, second retry and missing record. Compare every projected field.
                for (int id = count - 2; id <= count + 1; id++) {
                    var expected = db.rows(VIEW, id);
                    if (expected.size() != (id > count ? 0 : 1) || !expected.equals(db.rows(Studio.JOB_BY_ID, id, id))) {
                        throw new AssertionError("Job projection mismatch for " + id);
                    }
                }
                compare(db, "retry details (forward view vs reverse lookup)", VIEW, Studio.JOB_BY_ID, count);
                if (!db.rows(POLL).isEmpty()) throw new AssertionError("Expected an empty queue");
                compare(db, "empty queue (table scan vs composite index)", SCAN, POLL);
                db.execute("""
                        INSERT INTO generation_jobs(requirements_id,instruction,provider,model,status)
                        VALUES(1,'last','demo','new','queued')
                        """);
                if (Database.number(db.one(POLL), "id") != count + 1) throw new AssertionError("Wrong job");
                compare(db, "one queued after history (table scan vs composite index)", SCAN, POLL);
        }
    }

    private static void populate(Database db, int count) throws Exception {
        db.transaction(() -> {
            db.execute("INSERT INTO decks(id,title) VALUES(1,'demo')");
            db.execute("INSERT INTO slides(id,deck_id,position,title) VALUES(1,1,1,'slide')");
            db.execute("""
                    INSERT INTO slide_requirements(id,slide_id,revision,page_type,required_text,content,local_style)
                    VALUES(1,1,1,'content','title','body','style')
                    """);
            // Eight originals per ten attempts. The last two retry the eighth job in sequence.
            db.execute("""
                    INSERT INTO generation_jobs(id,requirements_id,retry_of_job_id,instruction,provider,model,
                                                unit_price_cents,status)
                    WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x<?)
                    SELECT x, CASE WHEN x%10 NOT IN (9,0) THEN 1 END,
                           CASE WHEN x%10 IN (9,0) THEN x-1 END,
                           CASE WHEN x%10 NOT IN (9,0) THEN concat('input ',x) END,
                           'demo',concat('model-',x), CASE x%10 WHEN 8 THEN 0 WHEN 9 THEN 10 END, 'queued'
                    FROM seq
                    """, count);
            db.execute("UPDATE generation_jobs SET status='running'");
            db.execute("UPDATE generation_jobs SET status='failed'");
            return null;
        });
    }

    private static Object[] bind(String sql, Object[] params) {
        return sql.equals(Studio.JOB_BY_ID) ? new Object[]{params[0], params[0]} : params;
    }

    private static void plan(Database db, String sql, Object... parameters) throws Exception {
        for (var row : db.rows("EXPLAIN " + sql, bind(sql, parameters))) System.out.println(row);
    }

    private static void compare(Database db, String label, String before, String after, Object... params) throws Exception {
        if (!db.rows(before, bind(before, params)).equals(db.rows(after, bind(after, params)))) throw new AssertionError(label);
        System.out.println(label);
        String[] queries = {before, after};
        for (String sql : queries) {
            plan(db, sql, params);
        }
        for (int i = 0; i < WARMUP; i++) {
            for (String sql : queries) db.rows(sql, bind(sql, params));
        }
        long[][] times = new long[2][SAMPLES * ROUNDS];
        for (int round = 0; round < ROUNDS; round++) {
            int start = round * SAMPLES, end = start + SAMPLES;
            for (int i = start; i < end; i++) {
                // Alternate the first query in each pair to limit warm-cache and scheduling bias.
                for (int j = 0; j < 2; j++) {
                    int k = (i + j) % 2;
                    long t = System.nanoTime();
                    db.rows(queries[k], bind(queries[k], params));
                    times[k][i] = System.nanoTime() - t;
                }
            }
            for (long[] samples : times) Arrays.sort(samples, start, end);
            int mid = start + SAMPLES / 2;
            System.out.printf(Locale.ROOT, "  round %d median (ms) %.4f -> %.4f%n",
                    round + 1, times[0][mid] / 1e6, times[1][mid] / 1e6);
        }
        for (long[] samples : times) Arrays.sort(samples);
        int mid = SAMPLES * ROUNDS / 2;
        System.out.printf(Locale.ROOT, "  overall median (ms) %.4f -> %.4f%n",
                times[0][mid] / 1e6, times[1][mid] / 1e6);
    }
}
