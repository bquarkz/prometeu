package p.studio.ui.javafx.components;

import javafx.scene.shape.SVGPath;
import p.studio.ui.javafx.appearance.IconSet;

/** Built-in pixel icons, including Pixelarticons paths distributed under the MIT license. */
public final class PixelIcons {
    private PixelIcons() {}

    public static SVGPath create(String name) {
        var icon = new SVGPath();
        icon.setContent(builtinPath(name));
        return icon;
    }

    public static String path(String name, IconSet set) {
        String installed = set.path(name);
        return installed == null ? builtinPath(name) : installed;
    }

    private static String builtinPath(String name) {
        return switch (name) {
            case "TILE_ERASER" ->
                    "M8 3h7v2h2v2h2v2h2v4h-2v2h-2v2h-2v2h-2v2H6v-2H4v-2H2v-4h2v-2h2V9h2V7h2V5H8zm2 4v2H8v2H6v2H4v2h2v2h2v2h4v-2h2v-2h2v-2h2V9h-2V7zm-2 4h2v2h2v2h2v2h-2v-2h-2v-2H8z";
            case "TILE_FILL" ->
                    "M8 2h2v2h2v2h2v2h2v2h2v4h-2v2H6v-2H4v-4h2V8h2V6H6V4h2zm2 6H8v2H6v2h10v-2h-2V8h-2V6h-2zm10 7h2v3h-2v2h-2v-2h-2v-3h2v-2h2zM3 20h12v2H3z";
            case "TILE_FLIP_X" ->
                    "M11 2h2v20h-2zM2 10h2V8h2V6h2v4h2v4H8v4H6v-2H4v-2H2zm20 0h-2V8h-2V6h-2v4h-2v4h2v4h2v-2h2v-2h2z";
            case "TILE_FLIP_Y" ->
                    "M2 11h20v2H2zM10 2h4v2h2v2h2v2h-4v2h-4V8H6V6h2V4h2zm0 20h4v-2h2v-2h2v-2h-4v-2h-4v2H6v2h2v2h2z";
            case "TILE_GRID" ->
                    "M2 2h20v20H2zm2 2v4h4V4zm6 0v4h4V4zm6 0v4h4V4zM4 10v4h4v-4zm6 0v4h4v-4zm6 0v4h4v-4zM4 16v4h4v-4zm6 0v4h4v-4zm6 0v4h4v-4z";
            case "EYE" ->
                    "M2 10h2V8h2V6h12v2h2v2h2v4h-2v2h-2v2H6v-2H4v-2H2zm4 0v4h2v2h8v-2h2v-4h-2V8H8v2zm4 0h4v4h-4z";
            case "EYE_OFF" ->
                    "M2 4h2v2h2v2h2v2h2v2h2v2h2v2h2v2h2v2h-2v-2h-2v-2h-2v-2h-2v-2H8v-2H6V8H4V6H2zM2 10h2v4h2v2h4v2H6v-2H4v-2H2zm6-4h10v2h2v2h2v4h-2v-4h-2V8h-8z";
            case "MOVE_UP" ->
                    "M11 20h2V4h-2zm2-12h2V6h-2zm2 2h2V8h-2zm2 2h2v-2h-2zm-6-4H9V6h2z M15 10H7V8h8zm2 2H5v-2h12z";
            case "MOVE_DOWN" -> "M13 12h6v2h-2v2h-2v2h-2v2h-2v-2H9v-2H7v-2H5v-2h6V4h2v8Z";
            case "PLAY", "ENTRY", "ENTRYPOINT_BADGE", "ENTRYPOINT_FILE" ->
                    "M15 11h-2V9h2zm0 4h-2v-2h2zm-2 2h-2v-2h2zm0-8h-2V7h2zm-2-2H9V5h2zM9 21H7V3h2zm6-8h2v-2h-2zm-6 4h2v2H9z";
            case "PAUSE" -> "M10 20H4V4h6v16Zm8-16v16h-6V4h6Zm-4 2v12h2V6h-2ZM6 18h2V6H6v12Z";
            case "STOP" -> "M20 20H4V4H20V20ZM6 18H18V6H6V18ZM14 14H10V10H14V14Z";
            case "LOOP", "REFRESH" ->
                    "M16 4h2v6h-2zm-2-2h2v2h-2zm0 2h2v8h-2zM4 8H2v5h2z M4 6h16v2H4zm4 14H6v-6h2zm2 2H8v-2h2zm0-2H8v-8h2zm10-4h2v-5h-2z M20 18H4v-2h16z";
            case "REFRESH_CIRCLE" ->
                    "M8 3h8v2H8zM6 5h2v2H6zM4 7h2v8H4zM6 15h2v2H6zM8 17h8v2H8zM16 15h2v2h-2zM18 12h2v3h-2zM16 1h2v4h-2zM18 3h2v4h-2zM14 7h8v2h-8zM16 9h4v2h-4zM18 11h2v2h-2z";
            case "SELECT_ALL" ->
                    "M7 18H5v-2h2v2Zm6 0h-2v-2h2v2Zm-8-2H3v-2h2v2Zm4 0H7v-2h2v2Zm6-2v2h-2v-2h2ZM3 14H1v-2h2v2Zm8 0H9v-2h2v2Zm6 0h-2v-2h2v2Zm-4-2h-2v-2h2v2Zm6 0h-2v-2h2v2Zm-4-2h-2V8h2v2Zm6 0h-2V8h2v2Zm-4-2h-2V6h2v2Zm6 0h-2V6h2v2Z";
            case "SELECT_NONE" -> "M4 2h16v2H4zm0 18h16v2H4zM2 4h2v16H2zm18 0h2v16h-2z";
            case "SELECT_USED" ->
                    "M4 2h16v2H4zm0 18h16v2H4zM2 4h2v16H2zm18 0h2v16h-2zM7 12h2v2H7zm2 2h2v2H9zm2-2h2v2h-2zm2-2h2v2h-2zm2-2h2v2h-2z";
            case "OPEN", "FILES" ->
                    "M4 4h6v2H4zm0 14h16v2H4zM20 8h2v10h-2zM2 6h2v12H2zm8 0h10v2H10z";
            case "NEW" ->
                    "M4 2h16v2H4zm0 18h16v2H4zM2 4h2v16H2zm18 0h2v16h-2zM7 11h10v2H7z M11 17V7h2v10z";
            case "SAVE" ->
                    "M20 22H4V20H6V14H8V20H16V14H18V20H20V22ZM4 20H2V4H4V20ZM22 20H20V6H22V20ZM16 14H8V12H16V14ZM12 10H6V6H12V10ZM20 6H18V4H20V6ZM18 4H4V2H18V4Z";
            case "SAVE_ALL" ->
                    "M4 1h12v2H4zM2 3h2v14H2zm2 14h2v2H4zM16 3h2v2h-2zM8 5h12v2H8zM6 7h2v13H6zm14 0h2v13h-2zM8 20h12v2H8zm2-6h8v2h-8zm0 2h2v4h-2zm6 0h2v4h-2zm-6-8h6v3h-6z";
            case "SURFACE_FILE" ->
                    "M6 4H4v16h2zm10-2H6v2h10zm4 4h-2v14h2zm-2 14H6v2h12zM16 4h2v2h-2zm-4 0h2v6h-2z M12 8h6v2h-6zm-4 8h8v2H8zm0-4h8v2H8zm0-4h2v2H8z";
            case "FILE_SYMBOLS", "PROJECT_SYMBOLS", "SEARCH" ->
                    "M22 22h-2v-2h2v2Zm-2-2h-2v-2h2v2Zm-6-2H6v-2h8v2Zm4 0h-2v-2h2v2ZM6 16H4v-2h2v2Zm10 0h-2v-2h2v2ZM4 14H2V6h2v8Zm14 0h-2V6h2v8ZM6 6H4V4h2v2Zm10 0h-2V4h2v2Zm-2-2H6V2h8v2Z";
            case "REVEAL" ->
                    "M5 1h14v2H5zM3 3h2v2H3zm0 16h2v2H3zm16 0h2v2h-2zm0-16h2v2h-2zm2 2h2v14h-2zM5 21h14v2H5zM1 5h2v14H1zm8 0h6v2H9zM5 9h2v6H5zm4 8h6v2H9zm8-8h2v6h-2zm-6 0h2v2h-2zM7 7h2v2H7zm0 8h2v2H7zm8 0h2v2h-2zm0-8h2v2h-2zm-6 4h2v2H9zm2 2h2v2h-2zm2-2h2v2h-2z";
            case "LEARN" ->
                    "M2 6h2v4H2zm0 4h2v4H2zm0 4h2v4H2zm18-8h2v4h-2zm0 4h2v4h-2zm0 4h2v4h-2zM4 4h4v2H4zm0 8h4v-2H4zm0 4h4v-2H4zm0 4h4v-2H4zM16 4h4v2h-4zm0 8h4v-2h-4zm0 4h4v-2h-4zm0 4h4v-2h-4zM8 2h8v2H8zm0 12h8v-2H8zm0 4h8v-2H8zm0 4h8v-2H8z";
            case "RENAME_SYMBOL", "EDIT" ->
                    "M4 16H6V18H8V20H10V22H2V14H4V16ZM12 20H10V18H12V20ZM14 18H12V16H14V18ZM10 16H8V14H10V16ZM16 16H14V14H16V16ZM6 14H4V12H6V14ZM12 14H10V12H12V14ZM18 14H16V12H18V14ZM8 12H6V10H8V12ZM14 12H12V10H14V12ZM20 12H18V10H20V12ZM10 10H8V8H10V10ZM18 10H16V8H18V10ZM22 10H20V8H22V10ZM12 8H10V6H12V8ZM16 8H14V6H16V8ZM20 8H18V6H20V8ZM14 6H12V4H14V6ZM18 6H16V4H18V6ZM16 4H14V2H16V4Z";
            case "BACK", "MOVE_TAB_LEFT" ->
                    "M20 11v2H4v-2zM8 13v2H6v-2zm2 2v2H8v-2zm2 2v2h-2v-2zm-4-6V9H6v2z M10 15V7H8v8zm2 2V5h-2v12z";
            case "FORWARD", "MOVE_TAB_RIGHT" ->
                    "M4 11v2h16v-2zm12 2v2h2v-2zm-2 2v2h2v-2zm-2 2v2h2v-2zm4-6V9h2v2z M14 15V7h2v8zm-2 2V5h2v12z";
            case "HISTORY" ->
                    "M6 2h12v2H6zM2 6h2v12H2zm18 0h2v12h-2zm-2-2h2v2h-2zM4 4h2v2H4zm2 18h12v-2H6zm12-2h2v-2h-2zM4 20h2v-2H4zm7-14h2v7h-2zm2 7h2v2h-2zm2 2h2v2h-2z";
            case "BOOKMARK" ->
                    "M6 2h12v2H6zM4 4h2v18H4zm14 0h2v18h-2zm-2 16h2v2h-2zm-2-2h2v2h-2zm-8 2h2v2H6zm2-2h2v2H8zm2-2h4v2h-4z";
            case "BOOKMARK_FILLED" -> "M6 2h12v2H6zM4 4h16v18h-4v-2h-2v-2h-4v2H8v2H4z";
            case "COPY" ->
                    "M9 3H7v14h2zM5 7H3v14h2zm12-6H9v2h8zm4 4h-2v12h2zm-2 12H9v2h10zm-4 4H5v2h10zm2-18h2v2h-2zm-4 0h2v6h-2z M13 7h6v2h-6zM5 5h2v2H5zm10 14h2v2h-2z";
            case "CUT" ->
                    "M5 2h4v2H5zm0 12h4v2H5zm0-6h4v2H5zm0 12h4v2H5zM3 4h2v4H3zm0 12h2v4H3zM9 4h2v4H9zm0 12h2v4H9zm0-8h2v2H9zm2 2h2v2h-2zm-2 4h2v2H9zm2-2h2v2h-2zm2-2h2v2h-2zm2 4h2v2h-2zm2 2h2v2h-2zm2 2h2v2h-2zM15 8h2v2h-2zm2-2h2v2h-2zm2-2h2v2h-2z";
            case "DELETE" ->
                    "M18 22H6V20H18V22ZM9 6H15V4H17V6H22V8H20V20H18V8H6V20H4V8H2V6H7V4H9V6ZM15 4H9V2H15V4Z";
            case "CHECK" ->
                    "M10 18H8v-2h2v2Zm-2-2H6v-2h2v2Zm4-2v2h-2v-2h2Zm-6 0H4v-2h2v2Zm8 0h-2v-2h2v2Zm2-2h-2v-2h2v2Zm2-2h-2V8h2v2Zm2-2h-2V6h2v2Z";
            case "UNDO" ->
                    "M18 20h-6v-2h6v2Zm2-2h-2v-8h2v8Zm-10-4H8v-2H6v-2H4V8h2V6h2V4h2v4h8v2h-8v4Z";
            case "REDO" ->
                    "M6 20h6v-2H6v2Zm-2-2h2v-8H4v8Zm10-4h2v-2h2v-2h2V8h-2V6h-2V4h-2v4H6v2h8v4Z";
            case "MOVE" ->
                    "M13 2h2v2h2v2h-4v5h5V7h2v2h2v2h2v2h-2v2h-2v2h-2v-4h-5v5h4v2h-2v2h-2v2h-2v-2H9v-2H7v-2h4v-5H6v4H4v-2H2v-2H0v-2h2V9h2V7h2v4h5V6H7V4h2V2h2V0h2v2Z";
            case "LOCK", "LOCK_BADGE" ->
                    "M5 8h14v2H5zm0 12h14v2H5zM3 10h2v10H3zm16 0h2v10h-2zM7 4h2v4H7zm2-2h6v2H9zm6 2h2v4h-2z";
            case "UNLOCK" ->
                    "M5 8h14v2H5zm0 12h14v2H5zM3 10h2v10H3zm16 0h2v10h-2zM7 2h2v6H7zm2-2h6v2H9zm6 2h2v2h-2z";
            case "MINIMAP" ->
                    "M4 2h16v2H4zm0 18h16v2H4zM2 4h2v16H2zm18 0h2v16h-2zM4 8h16v2H4zm0 6h16v2H4z M8 4h2v16H8zm6 0h2v16h-2z";
            case "PASTE", "CLIPBOARD" ->
                    "M4 6h2v14H4zm2 14h12v2H6zM18 6h2v14h-2zM6 4h2v2H6zm10 0h2v2h-2zm-6-2h4v2h-4zm0 4h4v2h-4zM8 2h2v6H8zm6 0h2v6h-2z";
            case "FORMAT", "SUPPORT_FILE", "SUPPORT_BADGE", "SURFACE_BADGE" ->
                    "M11 18H9v-4h2v4Zm-4-1H5v-2h2v2Zm12-2v2h-2v-2h2ZM5 15H3v-2h2v2Zm16 0h-2v-2h2v2Zm-8-1h-2v-4h2v4ZM3 13H1v-2h2v2Zm20 0h-2v-2h2v2ZM5 11H3V9h2v2Zm16 0h-2V9h2v2Zm-6-1h-2V6h2v4ZM7 9H5V7h2v2Zm12 0h-2V7h2v2Z";
            case "DEBUG" ->
                    "M2 5h2v4H2zm20 0h-2v4h2zM4 9h2v2H4zm16 0h-2v2h2zM2 13h4v2H2zm20 0h-4v2h4zM4 17h2v2H4zm16 0h-2v2h2zM2 19h2v2H2zm20 0h-2v2h2zM6 11h12v2H6z M6 7h2v12H6zm10 0h2v12h-2zM8 19h8v2H8zM8 5h8v2H8z M11 15h2v6h-2zM8 1h2v6H8zm6 0h2v6h-2z";
            case "CAMERA" ->
                    "M3 6h4l2-2h6l2 2h4v14H3zm2 2v10h14V8zm7 1a4 4 0 1 0 0 8a4 4 0 0 0 0-8zm0 2a2 2 0 1 1 0 4a2 2 0 0 1 0-4z";
            case "FILE" ->
                    "M6 4H4v16h2zm10-2H6v2h10zm4 4h-2v14h2zm-2 14H6v2h12zM16 4h2v2h-2zm-4 0h2v6h-2z M12 8h6v2h-6z";
            case "PIN_TAB", "UNPIN_TAB" ->
                    "M6 2h12v2H6zM4 4h2v18H4zm14 0h2v18h-2zm-2 16h2v2h-2zm-2-2h2v2h-2zm-8 2h2v2H6zm2-2h2v2H8zm2-2h4v2h-4z";
            case "CLOSE_TAB", "CONFLICT_BADGE" ->
                    "M7 19H5V17H7V19ZM19 19H17V17H19V19ZM9 15V17H7V15H9ZM17 17H15V15H17V17ZM11 15H9V13H11V15ZM15 15H13V13H15V15ZM13 13H11V11H13V13ZM11 11H9V9H11V11ZM15 11H13V9H15V11ZM9 9H7V7H9V9ZM17 9H15V7H17V9ZM7 7H5V5H7V7ZM19 7H17V5H19V7Z";
            case "EXPAND_ALL" -> "M17 9v2h-2v2h-2v2h-2v-2H9v-2H7V9h10Z";
            case "COLLAPSE_ALL" -> "M17 15v-2h-2v-2h-2V9h-2v2H9v2H7v2h10Z";
            case "DISCLOSURE" -> "M5 2H9V4H12V7H15V10H18V14H15V17H12V20H9V22H5Z";
            case "DISCLOSURE_EXPANDED" -> "M2 5H22V9H20V12H17V15H14V18H10V15H7V12H4V9H2Z";
            case "DEPENDENCY_SDK" ->
                    "M3 4h2v17H3zm4 4h2v13H7zm4-2h2v15h-2zm4 0h2v5h-2zm2 5h2v5h-2zm2 5h2v5h-2z";
            case "DEPENDENCY_CORE" ->
                    "M5 3h14v2H5zm0 16h14v2H5zM3 5h2v14H3zm16 0h2v14h-2zM9 7h6v2H9zm0 8h6v2H9zM7 9h2v6H7zm8 0h2v6h-2zm-4-8h2v2h-2zm0 20h2v2h-2zM1 11h2v2H1zm20 0h2v2h-2zm0-4h2v2h-2zm0 8h2v2h-2zM1 15h2v2H1zm0-8h2v2H1zm6-6h2v2H7zm8 0h2v2h-2zm0 20h2v2h-2zm-8 0h2v2H7z";
            case "MODULE" ->
                    "M15 1h6v2h-6zm-2 2h2v6h-2zm2 6h6v2h-6zm6-6h2v6h-2zM3 5h6v2H3zM1 7h2v14H1zm2 14h14v2H3zm14-6h2v6h-2zM3 13h14v2H3z M9 7h2v14H9z";
            case "ERROR_BADGE" ->
                    "M6 2h12v2H6zm0 18h12v2H6zM2 6h2v12H2zm18 0h2v12h-2zm-2-2h2v2h-2zm-2 2h2v2h-2zm-2 2h2v2h-2zm-2 2h2v2h-2zm-2 2h2v2h-2zm-2 2h2v2H8zm-2 2h2v2H6zm12 2h2v2h-2zM4 4h2v2H4zm0 14h2v2H4z";
            case "WARNING_BADGE", "PROBLEMS" ->
                    "M2 10h2v2H2zm0 4h2v-2H2zm20-4h-2v2h2zm0 4h-2v-2h2zM4 8h2v2H4zm0 8h2v-2H4zm16-8h-2v2h2zm0 8h-2v-2h2zM6 6h2v2H6zm0 12h2v-2H6zM18 6h-2v2h2zm0 12h-2v-2h2zM8 4h2v2H8zm0 16h2v-2H8zm8-16h-2v2h2zm0 16h-2v-2h2zM10 2h2v2h-2zm0 20h2v-2h-2zm4-20h-2v2h2zm0 20h-2v-2h2zm-3-5h2v-2h-2zm0-4h2V7h-2z";
            case "INFO_BADGE" ->
                    "M4 2h16v2H4zm0 18h16v2H4zM2 4h2v16H2zm18 0h2v16h-2zm-9 5h2V7h-2zm0 8h2v-6h-2z";
            case "MODIFIED_BADGE" ->
                    "M6 2h12v2H6zm0 18h12v2H6zM2 6h2v12H2zm18 0h2v12h-2zm-2-2h2v2h-2zm0 14h2v2h-2zM4 4h2v2H4zm0 14h2v2H4z";
            case "ADD" -> "M13 11h7v2h-7v7h-2v-7H4v-2h7V4h2v7Z";
            case "REMOVE" -> "M4 11h16v2H4z";
            case "SOLUTION", "DEPENDENCIES" ->
                    "M4 2h4v2H4zm0 6h4v2H4zM2 4h2v4H2zm6 0h2v4H8zm8 10h4v2h-4zm0 6h4v2h-4zm-2-4h2v4h-2zm6 0h2v4h-2zM5 12h2v10H5zm7 0h2v2h-2zm-2-2h2v2h-2z";
            case "RIGHT_TOP", "RIGHT_BOTTOM" ->
                    "M20 20H4v-2h4v-8H4v8H2V6h2v2h16V6h2v12h-2v-8H10v8h10v2Zm0-14H4V4h16v2Z";
            case "ANALYSIS" ->
                    "M4 2h16v2H4zm2 5h2v2H6zm4 0h8v2h-8zm-4 4h2v2H6zm4 0h8v2h-8zm-4 4h2v2H6zm4 0h8v2h-8zm-6 5h16v2H4zM2 4h2v16H2zm18 0h2v16h-2z";
            case "LOGS" ->
                    "M4 2h16v2H4zm0 18h16v2H4zM2 4h2v16H2zm18 0h2v16h-2zM6 16h2v2H6zm2-2h2v2H8zm-2-2h2v2H6z";
            case "FILTER" ->
                    "M11 20H13V22H9V12H11V20ZM15 20H13V12H15V20ZM9 12H7V10H9V12ZM17 12H15V10H17V12ZM7 10H5V8H7V10ZM19 10H17V8H19V10ZM21 8H19V4H5V8H3V2H21V8Z";
            default -> throw new IllegalArgumentException("Unknown icon: " + name);
        };
    }
}
