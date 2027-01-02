package app.blitzfiles.compare;

/** Everything that differs between the apps: how to get to a screen, never how it is timed. */
final class Target {
    final String pkg;
    final String component;
    /** The node whose children are the list's rows. */
    final String listId;
    /** The node whose children are search results as they appear while typing. */
    String searchListId;
    /** "Internal storage" on the home screen: the end of a cold start. */
    final Want ready;
    /** What is tapped to search from home. */
    final Want search;

    private Target(String pkg, String activity, String listId, Want ready, String search) {
        this.pkg = pkg;
        this.component = pkg + "/" + activity;
        this.listId = pkg + ":id/" + listId;
        this.searchListId = this.listId;
        this.ready = ready;
        this.search = Want.viewId(pkg + ":id/" + search);
    }

    static Target of(String name) {
        switch (name) {
            case "blitz":
                // Its home screen has "Internal storage" below the fold, so it need not be visible.
                return new Target("app.blitzfiles", ".MainActivity", "file_list",
                        Want.labelAnywhere("Internal storage"), "search_field");
            case "samsung":
                return new Target("com.sec.android.app.myfiles", ".ui.MainActivity", "recycler_view",
                        Want.label("Internal storage"), "myfiles_search_src_text");
            case "google":
                // Its home screen has "Internal storage" below the fold, so it need not be visible.
                Target google = new Target("com.google.android.apps.nbu.files", ".home.HomeActivity",
                        "content_list", Want.labelAnywhere("Internal storage"), "search_menu_item");
                // As-you-type results are suggestions, in a list of their own.
                google.searchListId = google.pkg + ":id/search_suggestion_list";
                return google;
            default:
                throw new IllegalArgumentException("unknown app");
        }
    }
}
