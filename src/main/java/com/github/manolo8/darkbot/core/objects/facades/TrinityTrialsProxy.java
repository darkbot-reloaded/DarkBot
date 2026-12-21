package com.github.manolo8.darkbot.core.objects.facades;

import com.github.manolo8.darkbot.core.itf.Updatable;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.ToString;

import static com.github.manolo8.darkbot.Main.API;

/**
 * Trinity Trials data, kept by the game in its {@code TrinityTrialsMainProxy}.
 * <p>
 * The proxy only exists once the Trinity Trials window was opened after logging in. Each time the server sends the
 * state (the window is opened, an upgrade is started or skipped), the proxy points to new objects whose values never
 * change afterward, so the times left are the ones at the moment the state arrived. Those objects are only read
 * when they change.
 */
@Getter
public class TrinityTrialsProxy extends Updatable.Auto implements eu.darkbot.api.API.Singleton {
    /**
     * Epoch milliseconds the bot first read the current state, at most a bot tick after the game got it,
     * 0 while there is none.
     */
    private long seenAt;
    /** Seconds left of the Trinity Pass season when the state arrived, 0 if unknown. */
    private int passSecondsLeft;
    private final OrbitalSweeper orbitalSweeper = new OrbitalSweeper();

    @Getter(AccessLevel.NONE)
    private long pass;

    @Override
    public void update() {
        long viewData = address == 0 ? 0 : readAtom(0x48);
        long currentPass = viewData == 0 ? 0 : API.readAtom(viewData + 0x30);
        long sweeper = viewData == 0 ? 0 : API.readAtom(viewData + 0x38);
        if (currentPass == pass && sweeper == orbitalSweeper.address) return;

        if (currentPass != pass) {
            pass = currentPass;
            passSecondsLeft = currentPass == 0 ? 0 : API.readInt(currentPass + 0x30);
        }
        orbitalSweeper.updateIfChanged(sweeper);
        seenAt = currentPass == 0 && sweeper == 0 ? 0 : System.currentTimeMillis();
    }

    /**
     * State of the Orbital Sweeper module. Its address changes with every state the server sends, so a new address
     * tells that the values are fresh.
     */
    @Getter
    @ToString
    public static class OrbitalSweeper extends Auto {
        /** Seconds left of the running step when the state arrived. */
        private int secondsLeft;
        private boolean building;
        /** Amount owned of the currency the next step costs, and its price in it, see {@link #costLootId}. */
        private int owned, price;
        private int level;
        private boolean maxLevel;
        /** Loot id of the currency the next step costs. */
        private String costLootId;

        @Override
        public void update() {
            if (address == 0) {
                secondsLeft = owned = price = level = 0;
                building = maxLevel = false;
                costLootId = null;
                return;
            }
            secondsLeft = readInt(0x20);
            building = readBoolean(0x24);
            owned = readInt(0x2C);
            price = readInt(0x34);
            level = readInt(0x38);
            maxLevel = readBoolean(0x40);
            costLootId = readString(0x48);
        }
    }
}
