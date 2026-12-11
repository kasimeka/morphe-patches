import app.morphe.extension.shared.patches.TimelineSqlRewriter;
import app.morphe.extension.shared.patches.toolkit.DedupBreaker;
import app.morphe.extension.shared.patches.toolkit.ToolkitBatchPlanner;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Regression checks for patch/extension fixes (#99, #101, #103/#105, #106, #14).
 * Runs offline against production helpers and repository sources.
 */
public final class FixRegressionTest {
    private static int checks;

    private static final java.util.List<String> failures = new java.util.ArrayList<>();

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) {
            failures.add(message);
        }
    }

    private static void testTimelineSqlRewriter(String[] args) {
        // 1. Folder-scoped, memories, and internal lookup/sync/backup queries must remain untouched
        for (String folderSql : new String[]{
                "SELECT * FROM media WHERE local_media.bucket_id IN (123)",
                "SELECT * FROM media WHERE local_media.bucket_id = 123",
                "SELECT * FROM media WHERE bucket_id = 456",
                "SELECT * FROM media WHERE in_primary_storage IN (1)",
                "SELECT * FROM media WHERE +local_in_camera_folder = 1",
                "SELECT * FROM media WHERE media_store_id = 99",
                "SELECT * FROM media WHERE local_media_store_id IN (1,2)",
                "SELECT * FROM memories WHERE memories.memory_key IN ('a')",
                "SELECT * FROM (SELECT _id FROM media WHERE media._id IN(?) AND burst_media.bucket_id IS NULL)",
                "SELECT * FROM remote_media CROSS JOIN media USING (dedup_key) WHERE remote_media.media_key IN(?,?) AND burst_media.bucket_id IS NULL",
                "SELECT * FROM (SELECT _id FROM media WHERE burst_media.bucket_id IS NULL) LEFT JOIN local_media ON (media.dedup_key = local_media.dedup_key) WHERE local_media.desired_state = ?",
                "SELECT * FROM ((SELECT dedup_key FROM local_media WHERE dedup_key IN (SELECT original_fingerprint FROM edits WHERE status = 3))) WHERE burst_media.bucket_id IS NULL"
        }) {
            check(TimelineSqlRewriter.isFolderQuery(folderSql), "Expected non-timeline query exemption: " + folderSql);
            check(TimelineSqlRewriter.rewriteTimelineSqlQuery(folderSql, Set.of()).equals(folderSql),
                    "Non-timeline query should not be rewritten: " + folderSql);
        }
        String mainGridLikeSql = "SELECT media.dedup_key FROM (SELECT _id FROM media LEFT JOIN burst_media USING (dedup_key) "
                + "WHERE burst_media.bucket_id IS NULL AND (media.is_hidden = 0) AND media.is_archived = 0 AND media.is_deleted = 0 LIMIT 25) AS media "
                + "LEFT JOIN burst_media ON burst_media.dedup_key = media.dedup_key AND burst_media.bucket_id IS NULL "
                + "LEFT JOIN local_media ON (media.dedup_key = local_media.dedup_key AND ((local_media.state = 0 AND local_media.desired_state = 0) OR local_media.desired_state = 1))";
        check(!TimelineSqlRewriter.isFolderQuery(mainGridLikeSql),
                "Main timeline grid query with LEFT JOIN local_media falsely marked as folder query");
        String rewrittenMainGrid = TimelineSqlRewriter.rewriteTimelineSqlQuery(mainGridLikeSql, Set.of());
        check(rewrittenMainGrid.split("remote_media WHERE state = 0", -1).length - 1 == 1,
                "Top-level filter must only be injected once, not into outer LEFT JOIN burst_media");

        // 2. Neutralize v8.3 Laauf media.owner_package_name IN(...) while preserving media.owner_package_name NOT IN(...)
        String v83Sql = "SELECT media.dedup_key FROM media LEFT JOIN burst_media USING (dedup_key) "
                + "WHERE burst_media.bucket_id IS NULL "
                + "AND (media.is_hidden = 0 OR (has_local = 1 AND in_camera_folder = 0) "
                + "OR (owner_package_name IN('com.android.systemui'))) "
                + "AND (media.owner_package_name IS NULL OR media.upload_origin != 3 "
                + "OR media.owner_package_name IN('com.android.systemui') "
                + "OR (media.owner_package_name IN('com.google.android.apps.photos') AND IFNULL(media.is_recommended, 1) = 1)) "
                + "AND (media.owner_package_name IS NULL OR media.owner_package_name NOT IN('com.blocked')) "
                + "AND (media.trash_timestamp IS NULL OR media.trash_timestamp = 0) "
                + "AND media.is_archived = 0 AND media.is_deleted = 0";

        Set<String> cameraOnly = Set.of(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID);
        String rewrittenDefault = TimelineSqlRewriter.rewriteTimelineSqlQuery(v83Sql, cameraOnly);
        check(rewrittenDefault.contains("0=1 AND media.owner_package_name IN('com.android.systemui')"),
                "v8.3 media.owner_package_name IN( was not neutralized");
        check(rewrittenDefault.contains("0=1 AND media.owner_package_name IN('com.google.android.apps.photos')"),
                "v8.3 recommended media.owner_package_name IN( was not neutralized");
        check(!rewrittenDefault.contains("0=1 AND owner_package_name IN('com.android.systemui')"),
                "Unqualified owner_package_name IN( must not be neutralized; 8.3 always qualifies it");
        check(rewrittenDefault.contains("media.owner_package_name NOT IN('com.blocked')")
                && !rewrittenDefault.contains("0=1 AND media.owner_package_name NOT IN"),
                "NOT IN( must not be rewritten as 0=1 AND");
        check(!rewrittenDefault.contains("OR (has_local = 1 AND in_camera_folder = 0)"),
                "has_local bypass survived");
        check(rewrittenDefault.contains("bucket_id NOT IN (" + TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID + ")"),
                "Default Camera-only query must exclude unselected local_media folders");
        check(rewrittenDefault.contains("remote_media WHERE state = 0"),
                "Active cloud condition missing in default query");

        // 3. Hide Camera & omit all local folders
        String rewrittenHideAll = TimelineSqlRewriter.rewriteTimelineSqlQuery(
                v83Sql + " AND local_media.in_camera_folder = 1", Set.of());
        check(rewrittenHideAll.contains("local_media.in_camera_folder = -1"),
                "Hide camera did not neutralize local_media.in_camera_folder = 1");
        check(!rewrittenHideAll.contains("media.in_camera_folder = 1"),
                "Hide camera must not allow media.in_camera_folder = 1");

        // 4. Custom folder selection + hide camera
        Set<String> customOnly = new HashSet<>(Arrays.asList("540528482"));
        String rewrittenCustom = TimelineSqlRewriter.rewriteTimelineSqlQuery(
                v83Sql + " AND local_media.in_camera_folder = 1", customOnly);
        check(rewrittenCustom.contains("local_media.bucket_id IN (540528482)"),
                "Custom bucket did not rewrite local_media.in_camera_folder");
        check(rewrittenCustom.contains("(media.is_hidden = 0 OR (media.dedup_key IN (SELECT dedup_key FROM local_media WHERE bucket_id IN (540528482)"),
                "Custom bucket did not bypass media.is_hidden = 0");

        // 5. Fallback when burst_media.bucket_id IS NULL is absent (e.g. header count query)
        String noBurstSql = "SELECT date_header_utc_timestamp, COUNT(*) FROM media "
                + "WHERE media.is_hidden = 0 AND (media.trash_timestamp IS NULL OR media.trash_timestamp = 0) AND media.is_deleted = 0 GROUP BY date_header_utc_timestamp";
        String rewrittenNoBurst = TimelineSqlRewriter.rewriteTimelineSqlQuery(noBurstSql, cameraOnly);
        check(rewrittenNoBurst.indexOf("media.is_deleted = 0 AND ((") > 0,
                "Fallback top-level filter not injected after media.is_deleted = 0");

        // 6. Exclude ("Hide selected folders") modes (#110)
        // Folder-scoped queries must still remain exempt in both exclude sub-modes.
        String sampleFolderSql = "SELECT * FROM media WHERE local_media.bucket_id IN (123)";
        check(TimelineSqlRewriter.rewriteTimelineSqlQuery(sampleFolderSql, Set.of("123"), true, true).equals(sampleFolderSql),
                "Folder query must stay exempt in exclude/auto-show mode");
        check(TimelineSqlRewriter.rewriteTimelineSqlQuery(sampleFolderSql, Set.of("123"), true, false).equals(sampleFolderSql),
                "Folder query must stay exempt in exclude/stock mode");

        // Option B (stock defaults minus hidden) with no hidden folders returns SQL verbatim.
        String exclStockNone = TimelineSqlRewriter.rewriteTimelineSqlQuery(v83Sql, Set.of(), true, false);
        check(exclStockNone.equals(v83Sql),
                "Exclude stock-defaults mode with empty hidden set must leave SQL untouched");

        // Option A (true blocklist) bypasses is_hidden = 0 so newly created unbacked folders auto-show.
        String exclAllNone = TimelineSqlRewriter.rewriteTimelineSqlQuery(v83Sql, Set.of(), true, true);
        check(exclAllNone.contains("(media.is_hidden = 0 OR (media.dedup_key IN (SELECT dedup_key FROM local_media WHERE"),
                "Exclude auto-show mode must bypass media.is_hidden = 0 for non-hidden local folders");

        String exclAllHideCamWork = TimelineSqlRewriter.rewriteTimelineSqlQuery(
                v83Sql, new HashSet<>(Arrays.asList(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "777888999")), true, true);
        check(exclAllHideCamWork.contains("media.dedup_key NOT IN (SELECT dedup_key FROM local_media WHERE (bucket_id IN (")
                && exclAllHideCamWork.contains("LOWER(COALESCE(folder_name, '')) = 'camera'"),
                "Exclude auto-show mode hiding Camera+Work must emit NOT IN exclusion with Camera guard");

        String exclAllHideScr = TimelineSqlRewriter.rewriteTimelineSqlQuery(
                v83Sql, Set.of("1028075469"), true, true);
        String exclStockHideCamScr = TimelineSqlRewriter.rewriteTimelineSqlQuery(
                v83Sql, new HashSet<>(Arrays.asList(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "1028075469")), true, false);
        check(!exclStockHideCamScr.contains("(media.is_hidden = 0 OR (media.dedup_key IN"),
                "Exclude stock-defaults mode must NOT inject local_media bypass into media.is_hidden = 0");

        // Stock query without the "Show content from other apps" (has_local=1) clause:
        // verifies Option A auto-shows unbacked is_hidden=1 folders while Option B preserves stock visibility.
        String stockStrictSql = "SELECT media.dedup_key FROM media LEFT JOIN burst_media USING (dedup_key) "
                + "WHERE burst_media.bucket_id IS NULL "
                + "AND (media.is_hidden = 0 OR (owner_package_name IN('com.android.systemui'))) "
                + "AND NOT EXISTS (SELECT 1 FROM remote_media rm WHERE rm.dedup_key = media.dedup_key AND rm.state != 0) "
                + "AND (media.trash_timestamp IS NULL OR media.trash_timestamp = 0) "
                + "AND media.is_archived = 0 AND media.is_deleted = 0";
        String exclStrictStockNone = TimelineSqlRewriter.rewriteTimelineSqlQuery(stockStrictSql, Set.of(), true, false);
        String exclStrictStockHideCamScr = TimelineSqlRewriter.rewriteTimelineSqlQuery(
                stockStrictSql, new HashSet<>(Arrays.asList(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "1028075469")), true, false);
        String exclStrictAllHideCamWork = TimelineSqlRewriter.rewriteTimelineSqlQuery(
                stockStrictSql, new HashSet<>(Arrays.asList(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "777888999")), true, true);

        String exclNoBurstHideCam = TimelineSqlRewriter.rewriteTimelineSqlQuery(
                noBurstSql, Set.of(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID), true, true);

        // 7. Additional TimelineSqlRewriter edge cases: no-space local_media.in_camera_folder=1,
        //    +is_hidden = 0, NOT\nIN, null buckets fallback, sanitizeBuckets whitespace, isFolderQuery markers
        String noSpaceSql = v83Sql + " AND local_media.in_camera_folder=1 AND +media.is_hidden = 0";
        String noSpaceCustom = TimelineSqlRewriter.rewriteTimelineSqlQuery(noSpaceSql, Set.of(" 540528482 ", ""));
        check(noSpaceCustom.contains("local_media.bucket_id IN (540528482)"),
                "No-space local_media.in_camera_folder=1 with custom bucket was not rewritten");
        check(noSpaceCustom.contains("(+media.is_hidden = 0 OR"),
                "+media.is_hidden = 0 bypass missing");

        String newlineNotInSql = v83Sql.replace("NOT IN('com.blocked')", "NOT\nIN('com.blocked')");
        String rewrittenNewlineNotIn = TimelineSqlRewriter.rewriteTimelineSqlQuery(newlineNotInSql, cameraOnly);
        check(rewrittenNewlineNotIn.contains("media.owner_package_name NOT\nIN('com.blocked')")
                        && !rewrittenNewlineNotIn.contains("0=1 AND media.owner_package_name NOT\nIN"),
                "NOT\\nIN must not be rewritten as 0=1 AND");

        check(TimelineSqlRewriter.rewriteTimelineSqlQuery(v83Sql, null).contains(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID),
                "Null buckets in include mode must default to Camera bucket");

        // Non-numeric / SQL-injection bucket strings must be rejected by sanitizeBuckets
        Set<String> injectedBuckets = new HashSet<>(Arrays.asList("123); DROP TABLE media;--", "abc", "-1739773001"));
        String sanitizedSql = TimelineSqlRewriter.rewriteTimelineSqlQuery(v83Sql, injectedBuckets, true, true);
        check(!sanitizedSql.contains("DROP TABLE") && !sanitizedSql.contains("abc")
                        && sanitizedSql.contains(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID),
                "Non-integer bucket IDs must be stripped before SQL interpolation");

        for (String extraFolderSql : new String[]{
                "SELECT * FROM media WHERE local_media.bucket_id=123",
                "SELECT * FROM media WHERE bucket_id IN (1, 2)",
                "SELECT * FROM media WHERE +local_in_camera_folder=1",
                "SELECT * FROM media WHERE media_store_id=99",
                "SELECT * FROM media WHERE local_media_store_id = 42",
                "SELECT * FROM media WHERE media._id = 7",
                "SELECT * FROM media WHERE local_media.state = 0",
                "SELECT * FROM media WHERE dedup_key IN (SELECT original_fingerprint FROM edits WHERE status=3)"
        }) {
            check(TimelineSqlRewriter.isFolderQuery(extraFolderSql),
                    "Expected isFolderQuery=true for: " + extraFolderSql);
        }

        // mainGridLikeSql WITH real local_media join for SQLite execution
        String mainGridJoinSql = "SELECT media.dedup_key FROM media LEFT JOIN burst_media USING (dedup_key) "
                + "LEFT JOIN local_media ON (media.dedup_key = local_media.dedup_key) "
                + "WHERE burst_media.bucket_id IS NULL AND (media.is_hidden = 0) "
                + "AND (media.trash_timestamp IS NULL OR media.trash_timestamp = 0) "
                + "AND media.is_archived = 0 AND media.is_deleted = 0 "
                + "AND (burst_media.is_primary != 0 OR burst_media.is_primary IS NULL)";

        // If invoked with --emit-sql, print the SQL scenarios for external SQLite execution
        if (args != null && args.length > 0 && "--emit-sql".equals(args[0])) {
            System.out.println("SQL_DEFAULT=" + rewrittenDefault);
            System.out.println("SQL_HIDE_ALL=" + rewrittenHideAll);
            System.out.println("SQL_CUSTOM_DL=" + TimelineSqlRewriter.rewriteTimelineSqlQuery(
                    v83Sql, new HashSet<>(Arrays.asList(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "540528482"))));
            System.out.println("SQL_INCL_SCR=" + TimelineSqlRewriter.rewriteTimelineSqlQuery(
                    v83Sql, new HashSet<>(Arrays.asList(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "1028075469"))));
            System.out.println("SQL_NO_BURST=" + rewrittenNoBurst);
            System.out.println("SQL_EXCL_ALL_NONE=" + exclAllNone);
            System.out.println("SQL_EXCL_ALL_HIDE_CAM_WORK=" + exclStrictAllHideCamWork);
            System.out.println("SQL_EXCL_ALL_HIDE_SCR=" + exclAllHideScr);
            System.out.println("SQL_EXCL_STOCK_NONE=" + exclStrictStockNone);
            System.out.println("SQL_EXCL_STOCK_HIDE_CAM_SCR=" + exclStrictStockHideCamScr);
            System.out.println("SQL_EXCL_NO_BURST=" + exclNoBurstHideCam);
            System.out.println("SQL_MAIN_GRID_CAM=" + TimelineSqlRewriter.rewriteTimelineSqlQuery(
                    mainGridJoinSql + " AND ((media.canonical_media_key IS NOT NULL) OR local_media.in_camera_folder = 1)", cameraOnly));
            System.out.println("SQL_MAIN_GRID_HIDE_CAM=" + TimelineSqlRewriter.rewriteTimelineSqlQuery(
                    mainGridJoinSql + " AND ((media.canonical_media_key IS NOT NULL) OR local_media.in_camera_folder = 1)", Set.of()));
            System.out.println("SQL_MAIN_GRID_CUSTOM_DL=" + TimelineSqlRewriter.rewriteTimelineSqlQuery(
                    mainGridJoinSql + " AND ((media.canonical_media_key IS NOT NULL) OR local_media.in_camera_folder = 1)", customOnly));
            System.out.println("SQL_MAIN_GRID_NO_LM=" + TimelineSqlRewriter.rewriteTimelineSqlQuery(
                    mainGridJoinSql, cameraOnly));
            System.out.println("SQL_MAIN_GRID_EXCL_HIDE_CAM=" + TimelineSqlRewriter.rewriteTimelineSqlQuery(
                    mainGridJoinSql, cameraOnly, true, true));
            System.out.println("SQL_REBUILD_SHOW_CAM=" + TimelineSqlRewriter.buildDateHeaderQuery(
                    true, Set.of(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID), false, true));
            System.out.println("SQL_REBUILD_SHOW_CAM_SCR=" + TimelineSqlRewriter.buildDateHeaderQuery(
                    true, Set.of(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "1028075469"), false, true));
            System.out.println("SQL_REBUILD_EXCL_OPT_A=" + TimelineSqlRewriter.buildDateHeaderQuery(
                    true, Set.of(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "777888999"), true, true));
            System.out.println("SQL_REBUILD_EXCL_OPT_B=" + TimelineSqlRewriter.buildDateHeaderQuery(
                    true, Set.of(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID, "1028075469"), true, false));
            System.out.println("SQL_REBUILD_NO_BURST=" + TimelineSqlRewriter.buildDateHeaderQuery(
                    false, Set.of(TimelineSqlRewriter.DEFAULT_CAMERA_BUCKET_ID), false, true));
        }
    }

    private static void testNoBareTrailingSmaliLabels(Path repoDir) throws IOException {
        Path kotlinRoot = repoDir.resolve("patches/src/main/kotlin");
        Pattern blockPattern = Pattern.compile(
                "(?:^|\\W)(addInstructionsWithLabels|addInstructionsAtControlFlowLabel|addInstructions|replaceInstructions|addInstruction)\\s*\\([^;{}]*?\"\"\"(.*?)\"\"\"\\s*(?:\\.(?:trimIndent|trimMargin)\\(\\)\\s*)?(?:,\\s*(?:ExternalLabel[^)]*\\))?)?\\s*\\)",
                Pattern.DOTALL
        );
        Pattern listLabelPattern = Pattern.compile("add\\(\"(:[A-Za-z0-9_$-]+)\"\\)\\s*(?://[^\\n]*)?\\n\\s*}");

        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(kotlinRoot)) {
            walk.filter(p -> p.toString().endsWith(".kt")).forEach(files::add);
        }
        check(!files.isEmpty(), "No Kotlin patch files found");

        for (Path file : files) {
            String content = Files.readString(file, StandardCharsets.UTF_8);

            Matcher bm = blockPattern.matcher(content);
            while (bm.find()) {
                String smali = bm.group(2);
                String[] lines = smali.split("\\R");
                String lastNonEmpty = "";
                for (int i = lines.length - 1; i >= 0; i--) {
                    String trimmed = lines[i].trim();
                    if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                        lastNonEmpty = trimmed;
                        break;
                    }
                }
                check(!lastNonEmpty.startsWith(":"),
                        "Bare trailing smali label '" + lastNonEmpty + "' in " + repoDir.relativize(file)
                                + " breaks morphe-patcher 2.8.0 (append nop)");
            }

            Matcher lm = listLabelPattern.matcher(content);
            check(!lm.find(),
                    "Bare trailing buildList label in " + repoDir.relativize(file)
                            + " breaks morphe-patcher 2.8.0 (append add(\"nop\"))");
        }
    }

    private static String readAll(Path repoDir, String... paths) throws IOException {
        StringBuilder all = new StringBuilder();
        for (String path : paths) {
            all.append(Files.readString(repoDir.resolve(path), StandardCharsets.UTF_8)).append('\n');
        }
        return all.toString();
    }

    private static void testToolkitSharedTrashAndBranding(Path repoDir) throws IOException {
        String photosGms = Files.readString(
                repoDir.resolve("patches/src/main/kotlin/app/morphe/patches/googlephotos/misc/gms/GmsCoreSupportPatch.kt"),
                StandardCharsets.UTF_8);
        check(photosGms.contains("key = \"package-name\"")
                && photosGms.contains("PHOTOS_PACKAGE_NAME")
                && photosGms.contains("MORPHE_PHOTOS_PACKAGE_NAME"),
                "Google Photos GmsCoreSupportPatch missing package-name options (#101)");

        // Session logging is a facade over slices; the crash attachment lives across them.
        String sessionLogMgr = readAll(repoDir,
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/diagnostics/SessionLogManager.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/diagnostics/DiagnosticReport.kt");
        check(sessionLogMgr.contains("ApplicationExitInfo")
                        && sessionLogMgr.contains("crashExcerpt(")
                        && sessionLogMgr.contains("Previous Session Crash / Exit Info"),
                "SessionLogManager missing crash excerpt / ApplicationExitInfo attachment (#112)");

        String sharedGms = Files.readString(
                repoDir.resolve("patches/src/main/kotlin/app/morphe/patches/shared/misc/gms/GmsCoreSupportPatch.kt"),
                StandardCharsets.UTF_8);
        check(!sharedGms.contains("keepOfficialPackageNameOption"),
                "Shared GmsCoreSupportPatch unexpectedly re-added keepOfficialPackageNameOption (#101)");
        check(sharedGms.contains("spoofProtoApplicationIdSetter(")
                        && sharedGms.contains("ChimeTargetBuilderFingerprint.methodOrNull")
                        && sharedGms.contains("GnpRegistrationTargetFingerprint.methodOrNull"),
                "Shared GmsCoreSupportPatch missing Chime/GNP protobuf application_id setter spoofing (#107)");

        String sharedGmsFp = Files.readString(
                repoDir.resolve("patches/src/main/kotlin/app/morphe/patches/shared/misc/gms/Fingerprints.kt"),
                StandardCharsets.UTF_8);
        check(sharedGmsFp.contains("object ChimeTargetBuilderFingerprint")
                        && sharedGmsFp.contains("object GnpRegistrationTargetFingerprint")
                        && sharedGmsFp.contains("object FirebaseInstallationsHeadersFingerprint"),
                "Shared GMS Fingerprints missing ChimeTargetBuilder / GnpRegistrationTarget / FirebaseInstallationsHeaders (#107)");

        // The timeline filter is a facade over slices; its guards live across them.
        String timelineFilter = readAll(repoDir,
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosTimelineFilter.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/TimelineGridCache.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/TimelineFolderPicker.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/TimelineFilterSettings.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/TimelineConfig.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/DeviceFolderScanner.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosDatabases.kt");
        check(timelineFilter.contains("\"main_grid_query_date_headers\"")
                        && timelineFilter.contains("ENABLE_WRITE_AHEAD_LOGGING")
                        && timelineFilter.contains("PRAGMA wal_checkpoint(TRUNCATE)")
                        && timelineFilter.contains(".commit()")
                        && timelineFilter.contains("\"all_photos\"")
                        && timelineFilter.contains("Utils.restartApp(activity)")
                        && timelineFilter.contains("TimelineSqlRewriter.buildDateHeaderQuery(")
                        && timelineFilter.contains("SELECT DISTINCT slot_id FROM header_map"),
                "PhotosTimelineFilter missing WAL-safe grid cache rebuild / restart (#106, #110)");
    }

    private static void testAuditHardeningInvariants(Path repoDir) throws IOException {
        String bytecodeUtils = Files.readString(
                repoDir.resolve("patches/src/main/kotlin/app/morphe/util/BytecodeUtils.kt"),
                StandardCharsets.UTF_8);
        check(bytecodeUtils.contains("invoke-static/range { v$viewRegister .. v$viewRegister }"),
                "BytecodeUtils.injectHideViewCall missing /range handling");
        check(bytecodeUtils.contains("returnType.first() == 'D'"),
                "BytecodeUtils.returnEarly(Double) missing 'D' check");
        check(bytecodeUtils.contains("check(returnType == 'L' || returnType == '[')"),
                "BytecodeUtils.returnEarly(Void?) inverted array check");
        check(bytecodeUtils.contains("acc or flag"),
                "BytecodeUtils.removeFlags missing bitwise OR accumulator");

        String resourceUtils = Files.readString(
                repoDir.resolve("patches/src/main/kotlin/app/morphe/util/ResourceUtils.kt"),
                StandardCharsets.UTF_8);
        check(resourceUtils.contains("for (i in 0 until stringsNode.length)"),
                "ResourceUtils.iterateXmlNodeChildren should iterate 0 until length");

        // The timeline filter is a facade over slices; its guards live across them.
        String timelineFilter = readAll(repoDir,
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosTimelineFilter.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/TimelineGridCache.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/TimelineFolderPicker.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/TimelineFilterSettings.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/TimelineConfig.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/DeviceFolderScanner.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosDatabases.kt");
        check(timelineFilter.contains("SQLiteDatabase.OPEN_READONLY")
                        && timelineFilter.contains("PRAGMA busy_timeout = 3000"),
                "PhotosTimelineFilter.getDeviceFolders should open gphotos db READONLY with busy_timeout");

        String gmsBackup = Files.readString(
                repoDir.resolve("patches/src/main/kotlin/app/morphe/patches/googlephotos/misc/gms/GmsCoreBackup.kt"),
                StandardCharsets.UTF_8);
        check(gmsBackup.contains("findDeadLowRegistersAt("),
                "GmsCoreBackup should select provably dead low scratch registers via CFG liveness");

        String sharedExt = Files.readString(
                repoDir.resolve("patches/src/main/kotlin/app/morphe/patches/googlephotos/misc/extension/SharedExtensionPatch.kt"),
                StandardCharsets.UTF_8);
        check(sharedExt.contains("FOREGROUND_SERVICE_DATA_SYNC")
                        && sharedExt.contains("ExportForegroundService")
                        && sharedExt.contains("dataSync"),
                "SharedExtensionPatch missing ExportForegroundService manifest registration");

        String engine = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/toolkit/MediaExportEngine.kt"),
                StandardCharsets.UTF_8);
        String verifier = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/toolkit/SafeOffloadVerifier.kt"),
                StandardCharsets.UTF_8);
        String remoteDownload = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/toolkit/RemoteDownload.kt"),
                StandardCharsets.UTF_8);
        check(engine.contains("DOWNLOAD_CONNECTIONS = 20")
                        && verifier.contains("UPLOAD_WINDOW = 200")
                        && verifier.contains("BATCH_SIZE = 50")
                        && engine.contains("entry.awaitsReupload()")
                        && remoteDownload.contains("isTransferComplete(")
                        && engine.contains("account?.let { handOffForReupload(it, entry) }")
                        && engine.contains("handOffForReupload(it, entry)")
                        && !engine.contains("°C")
                        && !engine.contains("Target Concurrency"),
                "MediaExportEngine missing connection/window/batch/dedup-guard/transfer-complete invariants or leaking thermal telemetry");

        String trusted = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/requests/TrustedGoogleMedia.kt"),
                StandardCharsets.UTF_8);
        check(trusted.contains("preAttachToken") && trusted.contains("openSingleConnection("),
                "TrustedGoogleMedia missing proactive credential attachment optimization");

        String fgService = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/toolkit/ExportForegroundService.kt"),
                StandardCharsets.UTF_8);
        check(fgService.contains("FOREGROUND_SERVICE_TYPE_DATA_SYNC")
                        && fgService.contains("onTimeout("),
                "ExportForegroundService missing dataSync foreground type or Android 15 onTimeout handler");

        String queueDlg = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/toolkit/ExportQueueDialog.kt"),
                StandardCharsets.UTF_8);
        check(queueDlg.contains("ListView") && queueDlg.contains("BaseAdapter"),
                "ExportQueueDialog should use recycled ListView adapter for large queues");

        String toolkitDlg = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/toolkit/ToolkitScreen.kt"),
                StandardCharsets.UTF_8);
        String offloadActions = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/toolkit/OffloadAction.kt"),
                StandardCharsets.UTF_8);
        check(!toolkitDlg.contains("buildDockedBottomBar(")
                        && !toolkitDlg.contains("Target Concurrency")
                        && !toolkitDlg.contains("buildHubSwitcher(")
                        && !toolkitDlg.contains("Filter")
                        && toolkitDlg.contains("Sources.itemsFor(account, reading, Purpose.OFFLOAD)")
                        && offloadActions.contains("is Source.Folder -> listOf(FREE_UP)"),
                "The Free up storage page must be a plain list with no filters, read its source for offloading, and offer only Free up storage for a phone folder");

        String uiPrimitives = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/settings/MorpheUiPrimitives.kt"),
                StandardCharsets.UTF_8);
        check(!uiPrimitives.contains("HUB_QUEUE")
                        && !uiPrimitives.contains("MaterialVectorDrawable")
                        && uiPrimitives.contains("fun applyEdgeToEdgeInsets(")
                        && uiPrimitives.contains("displayCutout()"),
                "MorpheUiPrimitives must keep edge-to-edge cutout insets and drop the hub switcher and drawn icons");

        String settingsScreen = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/settings/MorpheSettingsScreen.kt"),
                StandardCharsets.UTF_8);
        check(settingsScreen.contains("SettingsLayout.sections(")
                        && !settingsScreen.contains("MediaExportEngine")
                        && !settingsScreen.contains("StorageScanner")
                        && !settingsScreen.contains("buildHubSwitcher(")
                        && !settingsScreen.contains("MaterialVectorDrawable"),
                "MorpheSettingsScreen must stay a plain list that loads no export or storage state when it opens");

        // The model seeder is a facade over slices; its manager page lives in ModelManagerDialog.
        String modelSeeder = readAll(repoDir,
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosModelSeeder.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/ModelManagerDialog.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/ModelText.kt");
        check(modelSeeder.contains("Theme.get(")
                        && !modelSeeder.contains("0xFF1E1F22")
                        && !modelSeeder.contains("🤖")
                        && modelSeeder.contains("PREF_KEY_AUTO_DOWNLOAD_MODELS")
                        && modelSeeder.contains("fun autoDownload(")
                        && modelSeeder.contains("isBypassAutoDownload(")
                        && modelSeeder.contains("fun setAutoDownload(")
                        && modelSeeder.contains("deleteCachedModels(")
                        && modelSeeder.contains("\"Auto-download AI models\"")
                        && modelSeeder.contains("\"Delete models\""),
                "PhotosModelSeeder missing unified OLED/Light Theme, legacy cleanup, auto-download toggle, or delete cached models action");

        check(uiPrimitives.contains("0xFF0C0F10")
                        && uiPrimitives.contains("0xFF161B1D")
                        && uiPrimitives.contains("0xFFA7B3B0"),
                "MorpheUiPrimitives Theme missing OLED high-contrast dark surface/secondary text tokens");

        String[] unbundledHelpers = {
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhenotypeFlagManager.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/DeviceSpoofHelper.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/toolkit/ToolkitBindings.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/LocalCreationDownloader.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosOnlyBackupFilter.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosTimelineFilter.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosModelSeeder.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/StoryFontResolver.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/FloatingTabBarHelper.kt",
                "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/GmsCoreSupportPatch.kt",
        };
        for (String rel : unbundledHelpers) {
            String src = Files.readString(repoDir.resolve(rel), StandardCharsets.UTF_8);
            check(src.contains("fun isPatchIncluded(): Boolean = false")
                            || src.contains("public static boolean isPatchIncluded()") && src.contains("return false;"),
                    rel + " must expose public static boolean isPatchIncluded() defaulting to false");
        }
        String localCreation = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/LocalCreationDownloader.kt"),
                StandardCharsets.UTF_8);
        check(localCreation.contains("fun isDcimControlIncluded(): Boolean = false"),
                "LocalCreationDownloader must expose isDcimControlIncluded()");

        String seedData = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhenotypeSeedData.kt"),
                StandardCharsets.UTF_8);
        check(seedData.contains("PhenotypeFlagManager.isPatchIncluded()")
                        && seedData.contains("PhenotypeFlagManager.shouldApplyCuratedPresets()"),
                "PhenotypeSeedData must gate curated presets on PhenotypeFlagManager.isPatchIncluded() && shouldApplyCuratedPresets()");

        String photosOnlySrc = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/PhotosOnlyBackupFilter.kt"),
                StandardCharsets.UTF_8);
        check(photosOnlySrc.contains("fun getDefaultEnabled()"),
                "PhotosOnlyBackupFilter must expose getDefaultEnabled()");

        String utilsSrc = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/Utils.kt"),
                StandardCharsets.UTF_8);
        check(utilsSrc.contains("PhenotypeFlagManager.isPatchIncluded()")
                        && utilsSrc.contains("GmsCoreSupportPatch.isPatchIncluded()"),
                "Utils phenotype seeding must gate on PhenotypeFlagManager or GmsCoreSupportPatch");
    }

    private static void testStoryFontsAndAvatarsBounded(Path repoDir) throws IOException {
        String ext = "extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/";
        String fontPatch = Files.readString(repoDir.resolve(
                "patches/src/main/kotlin/app/morphe/patches/googlephotos/misc/engine/StoryFontsAndMemoriesPatch.kt"),
                StandardCharsets.UTF_8);
        String fonts = readAll(repoDir, ext + "StoryFontResolver.kt", ext + "storyfonts/FontStore.kt");
        check(!fontPatch.contains("ensureFontsAsync") && !fontPatch.contains("HomeActivityOnCreateFingerprint"),
                "Story fonts must not be fetched from a HomeActivity startup hook");
        check(!fonts.contains("FONTS.") && fonts.contains("FontCatalog.byFileName("),
                "Story fonts must be downloaded one at a time when a story asks, not as a whole catalogue");
        String avatars = readAll(repoDir, ext + "avatar/AvatarStore.kt", ext + "avatar/AvatarDownload.kt");
        check(fonts.contains("LruCache<String, ByteArray>") && avatars.contains("LruCache<String, Bitmap>")
                        && !avatars.contains("ConcurrentHashMap<String, Bitmap>"),
                "Font bytes and avatar bitmaps must sit in bounded LruCaches");
        check(!avatars.contains("RING_") && !avatars.contains("Paint.Style.STROKE"),
                "Avatars are masked to a circle without a drawn ring");
    }

    private static void testDedupBreakerContainers() throws IOException {
        Path tmpDir = Files.createTempDirectory("morphe-dedup-test");
        try {
            // 1. JPEG (SOI + APP0 + SOF0 marker)
            Path jpg = tmpDir.resolve("sample.jpg");
            Files.write(jpg, new byte[]{
                    (byte) 0xFF, (byte) 0xD8,
                    (byte) 0xFF, (byte) 0xE0, 0x00, 0x04, 0x00, 0x01,
                    (byte) 0xFF, (byte) 0xC0, 0x00, 0x02
            });
            check(DedupBreaker.tag(jpg.toFile(), "morphe-reupload:jpg1"), "DedupBreaker failed on JPEG");
            byte[] jpgOut = Files.readAllBytes(jpg);
            check(jpgOut.length > 12 && (jpgOut[8] & 0xFF) == 0xFF && (jpgOut[9] & 0xFF) == 0xFE,
                    "JPEG COM segment missing after tagging");

            // 2. PNG (signature + IEND)
            Path png = tmpDir.resolve("sample.png");
            Files.write(png, new byte[]{
                    (byte) 137, 80, 78, 71, 13, 10, 26, 10,
                    0, 0, 0, 0, 73, 69, 78, 68, (byte) 174, 66, 96, (byte) 130
            });
            check(DedupBreaker.tag(png.toFile(), "morphe-reupload:png1"), "DedupBreaker failed on PNG");
            byte[] pngOut = Files.readAllBytes(png);
            check(pngOut.length > 20
                            && pngOut[pngOut.length - 8] == 'I' && pngOut[pngOut.length - 7] == 'E'
                            && pngOut[pngOut.length - 6] == 'N' && pngOut[pngOut.length - 5] == 'D',
                    "PNG IEND trailer corrupted after tagging");

            // 3. ISO-BMFF (ftyp box)
            Path mp4 = tmpDir.resolve("sample.mp4");
            Files.write(mp4, new byte[]{
                    0, 0, 0, 12, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'
            });
            check(DedupBreaker.tag(mp4.toFile(), "morphe-reupload:mp41"), "DedupBreaker failed on ISO-BMFF");
            byte[] mp4Out = Files.readAllBytes(mp4);
            check(mp4Out.length > 12 && mp4Out[16] == 'f' && mp4Out[17] == 'r' && mp4Out[18] == 'e' && mp4Out[19] == 'e',
                    "ISO-BMFF free box not appended");

            // 4. GIF89a (header + minimal body + 0x3B trailer)
            Path gif = tmpDir.resolve("sample.gif");
            Files.write(gif, new byte[]{
                    'G', 'I', 'F', '8', '9', 'a', 1, 0, 1, 0, 0, 0, 0, 0x2C, 0x3B
            });
            check(DedupBreaker.tag(gif.toFile(), "morphe-reupload:gif1"), "DedupBreaker failed on GIF");
            byte[] gifOut = Files.readAllBytes(gif);
            check(gifOut.length > 15 && (gifOut[gifOut.length - 1] & 0xFF) == 0x3B
                            && (gifOut[14] & 0xFF) == 0x21 && (gifOut[15] & 0xFF) == 0xFE,
                    "GIF Comment extension / 0x3B trailer invalid");

            // 5. WebP (RIFF + VP8 chunk of 4 bytes)
            Path webp = tmpDir.resolve("sample.webp");
            Files.write(webp, new byte[]{
                    'R', 'I', 'F', 'F',
                    16, 0, 0, 0, // RIFF payload size = 16 (total 24 bytes)
                    'W', 'E', 'B', 'P',
                    'V', 'P', '8', ' ',
                    4, 0, 0, 0,
                    1, 2, 3, 4
            });
            check(DedupBreaker.tag(webp.toFile(), "morphe-reupload:webp1"), "DedupBreaker failed on WebP");
            byte[] webpOut = Files.readAllBytes(webp);
            long newRiffSz = (webpOut[4] & 0xFFL) | ((webpOut[5] & 0xFFL) << 8)
                    | ((webpOut[6] & 0xFFL) << 16) | ((webpOut[7] & 0xFFL) << 24);
            check(newRiffSz + 8L == webpOut.length && webpOut[24] == 'J' && webpOut[25] == 'U',
                    "WebP RIFF container size mismatch after JUNK chunk append");

            // 6. EBML (MKV / WebM)
            Path mkv = tmpDir.resolve("sample.mkv");
            ByteArrayOutputStream mkvBytes = new ByteArrayOutputStream();
            mkvBytes.write(new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, (byte) 0x84, 0x42, (byte) 0x86, (byte) 0x81, 0x01});
            mkvBytes.write(new byte[]{0x18, 0x53, (byte) 0x80, 0x67, (byte) 0x84, 0, 0, 0, 0});
            Files.write(mkv, mkvBytes.toByteArray());
            long origMkvLen = Files.size(mkv);
            check(DedupBreaker.tag(mkv.toFile(), "morphe-reupload:mkv1"), "DedupBreaker failed on MKV/EBML");
            byte[] mkvOut = Files.readAllBytes(mkv);
            check(mkvOut.length > origMkvLen && (mkvOut[(int) origMkvLen] & 0xFF) == 0xEC,
                    "MKV/EBML Void element missing after tagging");

            // 7. Unknown/corrupt format must fail cleanly rather than corrupting file
            Path unknown = tmpDir.resolve("unknown.bin");
            byte[] rawUnknown = "NOTMEDIA_PAYLOAD".getBytes(StandardCharsets.UTF_8);
            Files.write(unknown, rawUnknown);
            check(!DedupBreaker.tag(unknown.toFile(), "morphe-reupload:unk"),
                    "Unsupported file should return false from DedupBreaker.tag");
            check(Arrays.equals(Files.readAllBytes(unknown), rawUnknown),
                    "Unsupported file bytes must remain unmodified");

            // 8. ISO-BMFF 64-bit largesize box (>4 GB) via sparse RandomAccessFile
            Path largeMp4 = tmpDir.resolve("large_4gb.mp4");
            long hugeMdatSize = (1L << 32) + 64L; // > 4 GiB
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(largeMp4.toFile(), "rw")) {
                raf.write(new byte[]{0, 0, 0, 12, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'});
                // 64-bit mdat box: size32=1, type='mdat', 64-bit largesize
                raf.write(new byte[]{0, 0, 0, 1, 'm', 'd', 'a', 't'});
                raf.writeLong(hugeMdatSize);
                raf.setLength(12L + hugeMdatSize);
            }
            check(DedupBreaker.tag(largeMp4.toFile(), "morphe-reupload:huge64"),
                    "DedupBreaker must support >4 GB ISO-BMFF 64-bit largesize boxes");
            long taggedLargeLen = Files.size(largeMp4);
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(largeMp4.toFile(), "r")) {
                raf.seek(12L + hugeMdatSize);
                byte[] appended = new byte[8];
                raf.readFully(appended);
                check(taggedLargeLen > 12L + hugeMdatSize
                                && appended[4] == 'f' && appended[5] == 'r' && appended[6] == 'e' && appended[7] == 'e',
                        "Appended free box after >4 GB largesize box missing/misaligned");
            }

            // 9. Malformed ISO-BMFF boxes (size=0, negative largesize, truncated header) must not modify file
            Path badMp4Zero = tmpDir.resolve("bad_zero.mp4");
            byte[] badZeroBytes = new byte[]{
                    0, 0, 0, 12, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm',
                    0, 0, 0, 0, 'm', 'd', 'a', 't'
            };
            Files.write(badMp4Zero, badZeroBytes);
            check(!DedupBreaker.tag(badMp4Zero.toFile(), "morphe-reupload:bad0")
                            && Arrays.equals(Files.readAllBytes(badMp4Zero), badZeroBytes),
                    "ISO-BMFF size=0 box must fail cleanly without modifying bytes");

            Path badMp4Neg64 = tmpDir.resolve("bad_neg64.mp4");
            byte[] badNegBytes = new byte[]{
                    0, 0, 0, 12, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm',
                    0, 0, 0, 1, 'm', 'd', 'a', 't',
                    (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0, 0, 0, 32
            };
            Files.write(badMp4Neg64, badNegBytes);
            check(!DedupBreaker.tag(badMp4Neg64.toFile(), "morphe-reupload:badneg")
                            && Arrays.equals(Files.readAllBytes(badMp4Neg64), badNegBytes),
                    "Negative 64-bit largesize box must fail cleanly");
        } finally {
            try (Stream<Path> walk = Files.walk(tmpDir)) {
                walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            }
        }
    }

    private static void testToolkitBatchPlanner() {
        long gb = 1024L * 1024L * 1024L;
        long[] sizes = new long[]{20L * gb, 18L * gb, 12L * gb, 10L * gb, 3L * gb};
        boolean[] done = new boolean[]{true, false, false, false, false};
        ToolkitBatchPlanner.BatchSelection sel = ToolkitBatchPlanner.selectBatchIndices(sizes, done, 30L * gb);
        // index 0 is skipped (already done), index 1 (18 GB) fits, index 2 (12 GB) brings total to exact 30 GB
        check(sel.selectedIndices.equals(Arrays.asList(1, 2))
                        && sel.totalBytes == 30L * gb
                        && sel.skippedAlreadyDone == 1,
                "Smart batch slicer packed unexpected indices/sum: " + sel.selectedIndices + " sum=" + sel.totalBytes);

        // Oversized single item (> budget) skipped so subsequent smaller item still packs
        ToolkitBatchPlanner.BatchSelection outlier = ToolkitBatchPlanner.selectBatchIndices(
                new long[]{40L * gb, 8L * gb}, new boolean[]{false, false}, 20L * gb);
        check(outlier.selectedIndices.equals(Collections.singletonList(1)) && outlier.skippedTooLarge == 1,
                "Oversized outlier should be skipped rather than halting batch");

        check(Long.valueOf(1000L).equals(ToolkitBatchPlanner.parseContentRangeTotal("bytes 100-999/1000"))
                        && Long.valueOf(52000000L).equals(ToolkitBatchPlanner.parseContentRangeTotal("bytes */52000000"))
                        && ToolkitBatchPlanner.parseContentRangeTotal("bytes */*") == null,
                "Content-Range total parsing failed");
        check(ToolkitBatchPlanner.isTransferComplete(52_000_000L, 52_000_000L),
                "Complete server Content-Length below DB size_bytes must complete without looping");
        check(!ToolkitBatchPlanner.isTransferComplete(25_000_000L, 52_000_000L),
                "Short read below server Content-Length must remain incomplete for resume");
        check(ToolkitBatchPlanner.isTransferComplete(12_345L, null),
                "Chunked stream reaching clean EOF with unknown Content-Length must complete");
    }

    private static void testBackupNotificationsConfig(Path repoDir) throws IOException {
        String[] xmlPaths = {
                "patches/src/main/resources/app/morphe/patches/googlephotos/phenotype/com.google.android.apps.photos.phenotype.xml",
                "extensions/shared/library/src/main/assets/phenotype/com.google.android.apps.photos.phenotype.xml",
        };
        for (String rel : xmlPaths) {
            String xml = Files.readString(repoDir.resolve(rel), StandardCharsets.UTF_8);
            check(xml.contains("<boolean name=\"45365795\" value=\"true\" />"),
                    rel + " must enable photos.upload.notif_only (45365795) for backup progress notifications");
        }

        String dcimPatch = Files.readString(
                repoDir.resolve("patches/src/main/kotlin/app/morphe/patches/googlephotos/misc/backup/DCIMAndBackupControlPatch.kt"),
                StandardCharsets.UTF_8);
        check(dcimPatch.contains("morpheBackupNotifyUnchecked") && dcimPatch.contains("ImmutableTryBlock"),
                "BackupNotificationManager must guard scheduling safely instead of suppressing notifications with return-void");
    }

    private static void testMapNoMicroGLocationNag(Path repoDir) throws IOException {
        String gmsSupport = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/GmsCoreSupportPatch.kt"),
                StandardCharsets.UTF_8);
        check(!gmsSupport.contains("checkMicroGLocationPermission") && !gmsSupport.contains("isMicroGLocationGranted"),
                "GmsCoreSupportPatch must not prompt or gate on MicroG Location permission");

        String mapHelper = Files.readString(
                repoDir.resolve("extensions/shared/library/src/main/java/app/morphe/extension/shared/patches/map/PhotosMapHelper.kt"),
                StandardCharsets.UTF_8);
        check(!mapHelper.contains("MicroG Location Permission")
                        && !mapHelper.contains("isMicroGLocationGranted")
                        && mapHelper.contains("isMapStyleAvailable("),
                "PhotosMapHelper must guard missing Mapbox style assets without requiring MicroG Location permission");
    }

    private static void testAssetResourceParity(Path repoDir) throws Exception {
        String[] sharedFiles = {
                "phenotype/com.google.android.apps.photos.phenotype.xml",
                "phenotype/phenotype_account_file.xml",
                "fonts/Google_Sans_Text-Bold.ttf",
                "fonts/Google_Sans_Text-Medium.ttf",
                "fonts/Google_Sans_Text-Regular.ttf",
        };
        Path resBase = repoDir.resolve("patches/src/main/resources/app/morphe/patches/googlephotos");
        Path assetBase = repoDir.resolve("extensions/shared/library/src/main/assets");
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        for (String rel : sharedFiles) {
            Path resFile = resBase.resolve(rel);
            Path assetFile = assetBase.resolve(rel);
            check(Files.isRegularFile(resFile) && Files.isRegularFile(assetFile),
                    "Missing duplicated resource/asset pair: " + rel);
            byte[] h1 = sha256.digest(Files.readAllBytes(resFile));
            byte[] h2 = sha256.digest(Files.readAllBytes(assetFile));
            check(Arrays.equals(h1, h2),
                    "Drift detected between patches/resources and extensions/assets for " + rel);
        }
    }

    public static void main(String[] args) throws Exception {
        Path repoDir = Paths.get("").toAbsolutePath();
        testTimelineSqlRewriter(args);
        testNoBareTrailingSmaliLabels(repoDir);
        testToolkitSharedTrashAndBranding(repoDir);
        testAuditHardeningInvariants(repoDir);
        testStoryFontsAndAvatarsBounded(repoDir);
        testDedupBreakerContainers();
        testToolkitBatchPlanner();
        testBackupNotificationsConfig(repoDir);
        testMapNoMicroGLocationNag(repoDir);
        testAssetResourceParity(repoDir);
        if (!failures.isEmpty()) {
            failures.forEach(f -> System.err.println("FAILED: " + f));
            throw new AssertionError(failures.size() + " of " + checks + " fix regression checks failed");
        }
        System.out.println("Passed " + checks + " fix regression checks.");
    }
}
