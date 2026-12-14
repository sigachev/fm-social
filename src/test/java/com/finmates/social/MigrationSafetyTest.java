package com.finmates.social;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A new version runs its migrations at startup, before it is ready. If it then fails to become ready, the old version
 * keeps serving on the migrated schema. So a migration must not break the version before it: add a column (nullable or
 * with a default) first, start using it in that release, and drop or rename the old one a release later.
 * Migrations up to V25 were written before this check and are not scanned. A migration that has to break the
 * previous version anyway must say so with a line {@code -- breaking-ok: <why>}.
 */
class MigrationSafetyTest {

    private static final int BASELINE = 25;
    private static final Path DIR = Path.of("src/main/resources/db/migration");
    private static final Pattern VERSION = Pattern.compile("^V(\\d+)__.*\\.sql$");
    private static final List<Pattern> BREAKING = List.of(
            Pattern.compile("\\bdrop\\s+table\\b"),
            Pattern.compile("\\bdrop\\s+column\\b"),
            Pattern.compile("\\brename\\s+(column\\b|to\\b)"),
            Pattern.compile("\\balter\\s+column\\s+\\S+\\s+(set\\s+data\\s+)?type\\b"),
            Pattern.compile("\\bset\\s+not\\s+null\\b"));
    private static final Pattern ADD_NOT_NULL = Pattern.compile("\\badd\\s+(?!constraint\\b)(column\\s+)?(if\\s+not\\s+exists\\s+)?[^,;]*?\\bnot\\s+null\\b[^,;]*");

    @Test
    void newMigrationsKeepThePreviousVersionWorking() throws Exception {
        List<String> problems = new ArrayList<>();
        try (Stream<Path> files = Files.list(DIR)) {
            for (Path f : files.toList()) {
                Matcher v = VERSION.matcher(f.getFileName().toString());
                if (!v.matches() || Integer.parseInt(v.group(1)) <= BASELINE) continue;
                String sql = Files.readString(f);
                if (sql.contains("-- breaking-ok:")) continue;
                for (String p : problems(sql)) problems.add(f.getFileName() + ": " + p);
            }
        }
        assertThat(problems).as("migrations that break the version still running (see class comment)").isEmpty();
    }

    @Test
    void theCheckItself() {
        assertThat(problems("ALTER TABLE a ADD COLUMN b TEXT;")).isEmpty();
        assertThat(problems("ALTER TABLE a ADD COLUMN b INT NOT NULL DEFAULT 0;")).isEmpty();
        assertThat(problems("CREATE TABLE t (id BIGINT NOT NULL, name TEXT NOT NULL);")).isEmpty();
        assertThat(problems("-- drop column later\nALTER TABLE a ADD COLUMN b TEXT;")).isEmpty();
        assertThat(problems("ALTER TABLE a ADD COLUMN b INT NOT NULL;")).hasSize(1);
        assertThat(problems("ALTER TABLE a DROP COLUMN b;")).hasSize(1);
        assertThat(problems("ALTER TABLE a RENAME COLUMN b TO c;")).isNotEmpty();
        assertThat(problems("ALTER TABLE a ALTER COLUMN b TYPE BIGINT;")).hasSize(1);
        assertThat(problems("ALTER TABLE a ALTER COLUMN b SET NOT NULL;")).hasSize(1);
        assertThat(problems("DROP TABLE old_things;")).hasSize(1);
        assertThat(problems("ALTER TABLE a ADD CONSTRAINT c CHECK (b IS NOT NULL);")).isEmpty();
    }

    static List<String> problems(String sql) {
        String s = sql.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("--[^\\n]*", " ").toLowerCase();
        List<String> found = new ArrayList<>();
        for (Pattern p : BREAKING) {
            Matcher m = p.matcher(s);
            while (m.find()) found.add(m.group().replaceAll("\\s+", " "));
        }
        Matcher m = ADD_NOT_NULL.matcher(s);
        while (m.find()) if (!m.group().replaceAll("\\s+", " ").contains(" default ")) found.add(m.group().replaceAll("\\s+", " ").trim());
        return found;
    }
}
