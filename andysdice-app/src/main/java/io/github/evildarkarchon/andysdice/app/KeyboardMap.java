package io.github.evildarkarchon.andysdice.app;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.collections.WeakListChangeListener;
import javafx.scene.Node;
import javafx.scene.control.ListView;
import javafx.scene.control.Tab;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.stage.PopupWindow;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * The window's global shortcuts and in-window Esc precedence (spec §3.2 "Keyboard"):
 * <ul>
 *   <li>Ctrl+1 to Ctrl+4 pick the Saved, History, Look and Settings tabs, leaving any open {@link ErrorPopup} visible
 *       while focus stays in the box;</li>
 *   <li>Ctrl+L hides any open {@link ErrorPopup}, focuses the Roll Expression box, and selects all of it;</li>
 *   <li>Ctrl+R hides any open {@link ErrorPopup} and moves focus to the result strip, which is focusable but not a Tab
 *       stop;</li>
 *   <li>Ctrl+S opens {@link SavedRollDialog + New Saved Roll} pre-filled with the box's text (dismissing any open
 *       {@link ErrorPopup});</li>
 *   <li>Esc follows spec §3.2's precedence: an open popup or modal dialog first, then an open inline ✎ edit in
 *       {@link SavedTab}, then the Queued Roll, otherwise no-op (never skips).</li>
 * </ul>
 * There are no single-letter shortcuts: every one needs Ctrl, so typing in the box never triggers one.
 *
 * <p>All shortcuts and all in-window Esc handling run in a single root {@link KeyEvent#KEY_PRESSED} capturing filter
 * on {@link RollUi}, guarded at the top by {@link RollUi#failed()}:
 * <ul>
 *   <li>Popups ({@link ErrorPopup}, {@link NoticeBell}'s list, {@link HistoryTab}'s context menu, field right-click
 *       menus) are separate {@link PopupWindow}s and dialogs ({@link SavedRollDialog}, {@link ConfirmDialog}) are
 *       separate modal {@link Stage}s, so JavaFX dispatches Esc to them before {@link RollUi} sees it.</li>
 *   <li>A popup that auto-hides on Esc without consuming the event (such as a context menu or empty Notice list when
 *       nothing inside it has focus) lets the same key event continue into the main window; watching
 *       {@link Window#getWindows()} marks that turn's Esc as already spent so it never also cancels an inline edit or
 *       the Queued Roll.</li>
 *   <li>Capturing on {@link RollUi} runs ahead of the box's own key handling and ahead of {@link ListView}'s input map
 *       (which otherwise consumes Esc even with no cell edit active, both on the list itself and bubbling out of
 *       {@link SavedCell}'s inline editor).</li>
 * </ul>
 * Shift's Fast-forward stays on {@link Window} in {@link FastForward}, each list's and grid's own keys stay in its
 * tab, and the focus order comes from {@link RollUi}'s layout.
 *
 * <p>Thread contract: the JavaFX Application Thread.
 */
final class KeyboardMap {

    /** Ctrl+1 to Ctrl+4, in tab order; the number pad's digits work too. */
    private static final List<List<KeyCombination>> TAB_SHORTCUTS = List.of(
            digit(KeyCode.DIGIT1, KeyCode.NUMPAD1), digit(KeyCode.DIGIT2, KeyCode.NUMPAD2),
            digit(KeyCode.DIGIT3, KeyCode.NUMPAD3), digit(KeyCode.DIGIT4, KeyCode.NUMPAD4));

    /** Ctrl+L: focus the box and select its contents. */
    static final KeyCombination FOCUS_BOX = new KeyCodeCombination(KeyCode.L, KeyCombination.SHORTCUT_DOWN);

    /** Ctrl+R: focus the result strip. */
    static final KeyCombination FOCUS_RESULT = new KeyCodeCombination(KeyCode.R, KeyCombination.SHORTCUT_DOWN);

    /** Ctrl+S: open + New Saved Roll pre-filled from the Roll Expression box. */
    static final KeyCombination NEW_SHORTCUT = new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN);

    private final RollUi ui;
    private final RollEntry entry;
    private final SavedTab saved;
    /** Set while the key event under way hid one of this window's popups; cleared on the next FX turn. */
    private boolean popupJustHidden;
    /** Kept here, strongly: the toolkit's window list holds it only weakly. */
    private final ListChangeListener<Window> windowsListener;

    private KeyboardMap(RollUi ui, RollEntry entry, SavedTab saved) {
        this.ui = ui;
        this.entry = entry;
        this.saved = saved;
        // A popup that doesn't consume the events that auto-hide it (a ContextMenu, or an empty popup while nothing
        // in it has focus) hides on Esc and lets that same key event go on into this window, where it would cancel an
        // inline edit or the Queued Roll too (#62). Esc's first step is the popup's alone, so a popup of this window
        // hiding marks the key event under way as used up. The mark is cleared on the next turn: one key event is
        // dispatched within a turn, and the clearing is queued ahead of any later key. The list is the toolkit's, so
        // it holds the listener weakly and a closed window's map is let go.
        windowsListener = change -> {
            while (change.next()) {
                for (Window gone : change.getRemoved()) {
                    Window own = ui.getScene() == null ? null : ui.getScene().getWindow();
                    if (gone instanceof PopupWindow && !(gone instanceof Tooltip) && own != null
                            && RollUi.ownedBy(gone, own)) {
                        popupJustHidden = true;
                        Platform.runLater(() -> popupJustHidden = false);
                    }
                }
            }
        };
    }

    /**
     * Installs the sole root {@link KeyEvent#KEY_PRESSED} filter on a Roll UI, owning all global shortcuts and all
     * in-window Esc precedence. Once the session has {@link RollUi#failed failed}, shortcuts and Esc do nothing behind
     * {@link FailurePanel}.
     *
     * @param ui the Roll UI
     * @param entry the Roll Expression box owner
     * @param saved the Saved tab
     */
    static void install(RollUi ui, RollEntry entry, SavedTab saved) {
        KeyboardMap map = new KeyboardMap(
                Objects.requireNonNull(ui, "ui"),
                Objects.requireNonNull(entry, "entry"),
                Objects.requireNonNull(saved, "saved"));
        Window.getWindows().addListener(new WeakListChangeListener<>(map.windowsListener));
        ui.addEventFilter(KeyEvent.KEY_PRESSED, map::keyPressed);
    }

    private void keyPressed(KeyEvent event) {
        if (ui.failed()) {
            return;
        }
        if (event.getCode() == KeyCode.ESCAPE) {
            if (popupJustHidden || escape()) {
                event.consume();
            }
            return;
        }
        for (int i = 0; i < TAB_SHORTCUTS.size(); i++) {
            int index = i;
            if (TAB_SHORTCUTS.get(i).stream().anyMatch(shortcut -> shortcut.match(event))) {
                pickTab(ui.tabs().getTabs().get(index));
                event.consume();
                return;
            }
        }
        if (FOCUS_BOX.match(event)) {
            entry.focusAndSelectAll();
            event.consume();
        } else if (FOCUS_RESULT.match(event)) {
            entry.dismissError();
            ui.resultStrip().requestFocus();
            event.consume();
        } else if (NEW_SHORTCUT.match(event)) {
            saved.askNew(entry.text());
            event.consume();
        }
    }

    /**
     * In-window Esc precedence (spec §3.2 "Keyboard"): the error popup if it is somehow still up (it normally takes
     * Esc itself), else an open inline edit in the Saved tab, else the Queued Roll.
     */
    private boolean escape() {
        return entry.dismissError() || saved.cancelEdit() || entry.cancelQueued();
    }

    /**
     * Selects a tab. Focus stays where it was, unless it was inside the tab being hidden: then it moves to the tabs
     * themselves, rather than staying on a node no one can see.
     */
    private void pickTab(Tab tab) {
        Tab before = ui.tabs().getSelectionModel().getSelectedItem();
        Node focus = ui.getScene() == null ? null : ui.getScene().getFocusOwner();
        ui.tabs().getSelectionModel().select(tab);
        if (before != tab && focus != null && before != null && RollUi.within(focus, before.getContent())) {
            ui.tabs().requestFocus();
        }
    }

    private static List<KeyCombination> digit(KeyCode... codes) {
        return Arrays.stream(codes)
                .<KeyCombination>map(code -> new KeyCodeCombination(code, KeyCombination.SHORTCUT_DOWN))
                .toList();
    }
}
