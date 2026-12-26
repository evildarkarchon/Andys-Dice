package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSets;
import io.github.evildarkarchon.andysdice.core.look.Catalogue;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import io.github.evildarkarchon.andysdice.core.tray.Trays;
import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Everything the Look tab offers (spec §3.2 "Look tab", §3.3, §3.4): the Dice Set and Tray {@link Catalogue}s loaded
 * once at start-up from {@link DiceSets#FOLDER} and {@link Trays#FOLDER} under the data folder, with start-up
 * Notices and log summaries reported for skipped Player Files and unreadable folders.
 *
 * <p>Immutable once loaded, so any thread may share one.
 *
 * @param diceSets the built-in and loaded Player Dice Sets, plus any skipped files or folder error
 * @param trays the built-in and loaded Player Trays, plus any skipped files or folder error
 */
record LookCatalogue(Catalogue<DiceSet> diceSets, Catalogue<Tray> trays) {

    private static final System.Logger LOG = System.getLogger(LookCatalogue.class.getName());

    /**
     * Checks both catalogues are present.
     *
     * @throws NullPointerException if either catalogue is {@code null}
     */
    LookCatalogue {
        Objects.requireNonNull(diceSets, "diceSets");
        Objects.requireNonNull(trays, "trays");
    }

    /**
     * Reads the Player Files once at start-up from {@link DiceSets#FOLDER} and {@link Trays#FOLDER} under
     * {@code dataFolder}, posting Notices for any unreadable folder or skipped Player File and logging the load
     * summary.
     *
     * @param dataFolder the data folder ({@link DataFolder}); a missing player folder simply holds no files
     * @param notices where each folder warning or skipped file's Notice goes ({@code notices::post} in the app)
     * @return the loaded Dice Set and Tray catalogues
     * @throws NullPointerException if {@code dataFolder} or {@code notices} is {@code null}
     */
    static LookCatalogue load(Path dataFolder, Consumer<Notice> notices) {
        Objects.requireNonNull(dataFolder, "dataFolder");
        Objects.requireNonNull(notices, "notices");
        Catalogue<DiceSet> diceSets = DiceSets.load(dataFolder.resolve(DiceSets.FOLDER));
        Catalogue<Tray> trays = Trays.load(dataFolder.resolve(Trays.FOLDER));
        report(diceSets, notices);
        report(trays, notices);
        long playerDiceSets = diceSets.all().stream().filter(diceSets::isPlayerFile).count();
        long playerTrays = trays.all().stream().filter(trays::isPlayerFile).count();
        int skipped = diceSets.skipped().size() + trays.skipped().size();
        LOG.log(Level.INFO, "Player Files: " + playerDiceSets + " Dice Sets and " + playerTrays
                + " Trays read, " + skipped + " skipped, from " + dataFolder);
        return new LookCatalogue(diceSets, trays);
    }

    /** Logs and posts Notices for a catalogue's folder error (if any) and each skipped Player File. */
    private static void report(Catalogue<?> catalogue, Consumer<Notice> notices) {
        catalogue.folderError().ifPresent(error -> {
            LOG.log(Level.WARNING, "The folder " + error.folder() + " couldn't be listed", error.cause());
            Path name = error.folder().getFileName();
            String folderName = name != null ? name.toString() : error.folder().toString();
            notices.accept(new Notice("The " + folderName + " folder couldn't be read",
                    folderErrorDetail(error.cause())));
        });
        for (Catalogue.Skipped skipped : catalogue.skipped()) {
            notices.accept(new Notice(skipped.fileName() + " was skipped", skipped.reason()));
        }
    }

    /** Formats a folder listing failure's cause as the Notice detail, guarding against {@code null} or blank text. */
    private static String folderErrorDetail(IOException cause) {
        String message = cause.getMessage();
        String text = message == null || message.isBlank() ? "it can't be read" : message.strip();
        return "None of its files were loaded: " + (text.endsWith(".") ? text : text + ".");
    }
}
