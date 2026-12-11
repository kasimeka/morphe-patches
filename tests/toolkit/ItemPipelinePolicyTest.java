import app.morphe.extension.shared.patches.toolkit.ItemPipelinePolicy;

public final class ItemPipelinePolicyTest {
    private static int checks;

    private static void check(boolean ok, String m) {
        checks++;
        if (!ok) throw new AssertionError(m);
    }

    public static void main(String[] a) {
        check(ItemPipelinePolicy.localPath(null) == null, "No url, no path");
        check("/sdcard/a.jpg".equals(ItemPipelinePolicy.localPath("/sdcard/a.jpg")), "Absolute path kept");
        check("/sdcard/a.jpg".equals(ItemPipelinePolicy.localPath("file:///sdcard/a.jpg")), "file:// stripped");
        check(ItemPipelinePolicy.localPath("https://lh3.googleusercontent.com/x") == null, "Remote is not local");
        check(ItemPipelinePolicy.mayUseThumbnail(false, 0L, false), "Free photo may use a thumbnail");
        check(!ItemPipelinePolicy.mayUseThumbnail(true, 0L, false), "Never for video");
        check(!ItemPipelinePolicy.mayUseThumbnail(false, 5L, false), "Never for quota items");
        check(!ItemPipelinePolicy.mayUseThumbnail(false, 0L, true), "Never in Safe Offload");
        check(ItemPipelinePolicy.needsDedupTag(1L) && !ItemPipelinePolicy.needsDedupTag(0L), "Tag only quota items");
        check(ItemPipelinePolicy.copyIsComplete(90L, 100L), "90% is complete");
        check(!ItemPipelinePolicy.copyIsComplete(89L, 100L), "89% is not");
        check(ItemPipelinePolicy.copyIsComplete(5L, 0L), "Unknown original size accepts any copy");
        check(!ItemPipelinePolicy.copyIsComplete(0L, 0L), "An empty copy is never complete");
        check("Source media not found or inaccessible".equals(ItemPipelinePolicy.missingSourceMessage("")), "Default message");
        check("boom".equals(ItemPipelinePolicy.missingSourceMessage("boom")), "Earlier error kept");
        System.out.println("Passed " + checks + " item pipeline policy checks.");
    }
}
