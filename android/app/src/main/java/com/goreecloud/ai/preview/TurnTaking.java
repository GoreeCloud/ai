package com.goreecloud.ai.preview;

/**
 * Hears when someone has finished speaking, from loudness alone and only on this phone. It gets used to the room:
 * a fan or a car is not speech, and a short pause between words does not end a sentence.
 */
final class TurnTaking {
    enum Now { WAITING, SPEAKING, FINISHED, NOTHING_SAID }
    static final int PAUSE = 1_300, SHORTEST = 250, PATIENCE = 12_000;
    private final int patience;
    private float room = 200;
    private int spoken, quiet, waited;
    private boolean speaking;

    TurnTaking() { this(PATIENCE); }
    /** How long it waits for the first word, in milliseconds. */
    TurnTaking(int patience) { this.patience = patience; }

    /** One piece of sound and how many milliseconds it lasts. */
    Now hear(float loudness, int millis) {
        boolean loud = loudness > Math.max(350, room * 2.6f);
        // The room is learned quickly while it gets quieter and slowly while it gets louder, so that a voice does not count as the room.
        if (!loud) room += (loudness - room) * (loudness < room ? 0.3f : 0.05f);
        if (loud) { spoken += millis; quiet = 0; } else { quiet += millis; if (!speaking && quiet > 400) spoken = 0; }
        if (!speaking) {
            waited += millis;
            if (spoken >= SHORTEST) speaking = true;
            else return waited >= patience ? Now.NOTHING_SAID : Now.WAITING;
        }
        return quiet >= PAUSE ? Now.FINISHED : Now.SPEAKING;
    }
}
