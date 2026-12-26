package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.core.expression.ParseResult;
import io.github.evildarkarchon.andysdice.core.expression.RollExpression;
import io.github.evildarkarchon.andysdice.core.expression.RollExpressionParser;
import java.util.Objects;
import java.util.Optional;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;

/**
 * Owner of the Roll Expression box (spec §3.2 "Entry"): what Enter and the Roll button do with the box's text,
 * copying expressions into the box and submitting Rolls from tabs, reading the box's text, focusing and selecting all,
 * the {@link ErrorPopup}, the Queued Roll's "next: …" chip, and cancelling the Queued Roll. Window-wide shortcuts and
 * Esc precedence live in {@link KeyboardMap}.
 * <ul>
 *   <li>Errors are checked on Enter only. An invalid Roll Expression selects its span and shows its message in the
 *       {@link ErrorPopup}; nothing is rolled or queued, and a Roll already queued stays queued.</li>
 *   <li>A valid one is accepted: it rolls, or becomes the Queued Roll while Dice move ({@link RollController}), and
 *       the box keeps it with all of it selected, so typing replaces it and Enter rolls it again.</li>
 *   <li>Box copies, submissions, and focus-all hide any open {@link ErrorPopup} explicitly (even when the text did not
 *       change) and do nothing once the session has failed ({@link RollUi#failed}).</li>
 * </ul>
 *
 * <p>Thread contract: the JavaFX Application Thread.
 */
final class RollEntry {

    /** The chip's text before the Queued Roll's expression. */
    static final String NEXT_PREFIX = "next: ";

    private final RollUi ui;
    private final TextField box;
    private final RollController controller;
    private final ErrorPopup errorPopup;
    private final Label nextChip = new Label();

    /**
     * Wires entry into a Roll UI: Enter and the Roll button, the error popup, and the chip at the end of the toolbar.
     *
     * @param ui the Roll UI whose box this is
     * @param controller where accepted Rolls go, to roll or queue, and which holds the Queued Roll
     */
    RollEntry(RollUi ui, RollController controller) {
        this.ui = Objects.requireNonNull(ui, "ui");
        this.controller = Objects.requireNonNull(controller, "controller");
        box = ui.expressionBox();
        errorPopup = new ErrorPopup(box);

        // The chip follows the Roll button (spec §3.2 "Layout") and takes no room while nothing is queued.
        nextChip.getStyleClass().add("next-chip");
        nextChip.setVisible(false);
        nextChip.managedProperty().bind(nextChip.visibleProperty());
        ui.toolbar().getChildren().add(nextChip);
        // The chip follows the Queued Roll in each of the Roll's state snapshots.
        controller.addStateListener(state -> showQueued(state.queued()));

        ui.setOnRoll(this::enter);
    }

    /**
     * Does what Enter in the box does with its text: shows its error, or accepts it, rolling or queueing it and
     * selecting all of it. This is the one place a Player's input is parsed: the controller is handed the parsed
     * expression, never the text. Does nothing once the session has failed ({@link RollUi#failed}).
     *
     * @param text the box's text
     */
    void enter(String text) {
        Objects.requireNonNull(text, "text");
        if (ui.failed()) {
            return;
        }
        switch (RollExpressionParser.parse(text)) {
            case ParseResult.Invalid invalid -> errorPopup.show(invalid.error());
            case ParseResult.Valid valid -> submit(valid.expression(), Optional.empty());
        }
    }

    /**
     * Replaces the box's text with an expression (from a Saved Roll or Roll History entry, spec §3.2 "Entry"), hides
     * any open {@link ErrorPopup} even when the text did not change, and puts the caret at the end without changing
     * focus so list keys keep working. Does nothing once the session has failed ({@link RollUi#failed}).
     *
     * @param expression the expression to copy into the box
     */
    void copyToBox(String expression) {
        Objects.requireNonNull(expression, "expression");
        if (ui.failed()) {
            return;
        }
        errorPopup.hide();
        box.setText(expression);
        box.positionCaret(box.getLength());
    }

    /**
     * Submits a parsed Roll Expression with no Saved Roll name (as Enter in the box or rolling again from Roll History
     * does): hides any open {@link ErrorPopup}, puts the expression in the box when it differs, rolls or queues it,
     * focuses the box, and selects all of its text. Does nothing once the session has failed ({@link RollUi#failed}).
     *
     * @param expression the parsed Roll Expression
     */
    void submit(RollExpression expression) {
        submit(expression, Optional.empty());
    }

    /**
     * Submits a parsed Roll Expression, optionally carrying its Saved Roll's name: hides any open {@link ErrorPopup},
     * puts the expression in the box when it differs, rolls or queues it, focuses the box, and selects all of its text.
     * Does nothing once the session has failed ({@link RollUi#failed}).
     *
     * @param expression the parsed Roll Expression
     * @param savedRollName the Saved Roll's name, or empty for a Roll typed or taken from Roll History
     */
    void submit(RollExpression expression, Optional<String> savedRollName) {
        Objects.requireNonNull(expression, "expression");
        Objects.requireNonNull(savedRollName, "savedRollName");
        if (ui.failed()) {
            return;
        }
        errorPopup.hide();
        String source = expression.source();
        if (!source.equals(box.getText())) {
            box.setText(source);
        }
        controller.roll(expression, savedRollName);
        ui.focusBox();
        box.selectAll();
    }

    /**
     * Hides any open {@link ErrorPopup}, gives the Roll Expression box keyboard focus, and selects all of its text.
     * Does nothing once the session has failed ({@link RollUi#failed}).
     */
    void focusAndSelectAll() {
        if (ui.failed()) {
            return;
        }
        errorPopup.hide();
        ui.focusBox();
        box.selectAll();
    }

    /**
     * Returns the Roll Expression box's current text.
     *
     * @return the box's text
     */
    String text() {
        return box.getText();
    }

    /**
     * Hides the {@link ErrorPopup} if it is showing.
     *
     * @return {@code true} if the popup was showing and was hidden
     */
    boolean dismissError() {
        if (!errorPopup.isShowing()) {
            return false;
        }
        errorPopup.hide();
        return true;
    }

    /**
     * Drops the Queued Roll, if any.
     *
     * @return {@code true} if there was a Queued Roll to drop
     */
    boolean cancelQueued() {
        return controller.cancelQueued();
    }

    /**
     * Returns the error popup.
     *
     * @return the popup Enter shows an invalid expression's message in
     */
    ErrorPopup errorPopup() {
        return errorPopup;
    }

    /**
     * Returns the "next: …" chip.
     *
     * @return the label at the end of the toolbar, visible only while a Roll is queued
     */
    Label nextChip() {
        return nextChip;
    }

    private void showQueued(Optional<RollRequest> queued) {
        nextChip.setText(queued.map(roll -> NEXT_PREFIX + roll.expression().source().strip()).orElse(""));
        nextChip.setVisible(queued.isPresent());
    }
}
