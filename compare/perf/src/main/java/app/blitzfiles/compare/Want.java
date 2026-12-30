package app.blitzfiles.compare;

import android.app.UiAutomation;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.regex.Pattern;

/**
 * What must be on screen. Three kinds, each looked up the same way in every app:
 * <ul>
 * <li>a control, by view id;
 * <li>a fixed label of a home screen, by find-by-text (its text or description);
 * <li>a row of the app's list, by walking the list node. Find-by-text cannot be used for rows: it
 * returns nothing for Compose text (Files by Google) or for Blitz Files' custom-drawn rows.
 * </ul>
 */
final class Want {
    private String viewId;
    private String label;
    private Pattern row;
    /** How many of the list's children to walk; 0 for all of them. */
    private int children;
    private boolean offScreen;

    static Want viewId(String id) {
        Want w = new Want();
        w.viewId = id;
        return w;
    }

    static Want label(String label) {
        Want w = new Want();
        w.label = label;
        return w;
    }

    /** A label that counts even where it is scrolled off the screen. */
    static Want labelAnywhere(String label) {
        Want w = label(label);
        w.offScreen = true;
        return w;
    }

    static Want rows(String regex, int children) {
        Want w = new Want();
        w.row = Pattern.compile(regex);
        w.children = children;
        return w;
    }

    /** The row with exactly this name, wherever it is in the list. */
    static Want row(String name) {
        return rows(Pattern.quote(name), 0);
    }

    AccessibilityNodeInfo find(UiAutomation ua, AccessibilityNodeInfo root, String listId) {
        if (viewId != null) {
            for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByViewId(viewId)) {
                if (n.isVisibleToUser()) return n;
            }
            return null;
        }
        if (label != null) {
            for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByText(label)) {
                if ((offScreen || n.isVisibleToUser())
                        && (label.contentEquals(String.valueOf(n.getText()))
                        || label.contentEquals(String.valueOf(n.getContentDescription())))) {
                    return n;
                }
            }
            return null;
        }
        AccessibilityNodeInfo[] found = inList(ua, root, listId);
        return found == null ? null : found[1];
    }

    /** The list's child that holds the match: the whole row, however the app builds it. */
    AccessibilityNodeInfo wholeRow(UiAutomation ua, AccessibilityNodeInfo root, String listId) {
        AccessibilityNodeInfo[] found = inList(ua, root, listId);
        return found == null ? null : found[0];
    }

    /** {the list's child, the matching node in it}, or null. */
    private AccessibilityNodeInfo[] inList(UiAutomation ua, AccessibilityNodeInfo root, String listId) {
        // A walk reads cached nodes, which may be old; every check asks the app afresh.
        ua.clearCache();
        for (AccessibilityNodeInfo list : root.findAccessibilityNodeInfosByViewId(listId)) {
            int count = list.getChildCount();
            if (children > 0) count = Math.min(count, children);
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo row = child(list, i);
                AccessibilityNodeInfo match = walk(row);
                if (match != null) return new AccessibilityNodeInfo[] {row, match};
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo child(AccessibilityNodeInfo n, int i) {
        return n.getChild(i, AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_BREADTH_FIRST);
    }

    private AccessibilityNodeInfo walk(AccessibilityNodeInfo n) {
        if (n == null) return null;
        CharSequence s = n.getText();
        if (s != null && !n.isEditable() && n.isVisibleToUser() && row.matcher(s).matches()) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo found = walk(child(n, i));
            if (found != null) return found;
        }
        return null;
    }
}
