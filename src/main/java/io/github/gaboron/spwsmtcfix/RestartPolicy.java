package io.github.gaboron.spwsmtcfix;

/** A repair may request confirmation; a healthy startup stays quiet. */
final class RestartPolicy {
    enum Action { PROMPT, NONE }

    static Action afterCheck(boolean repaired) {
        return repaired ? Action.PROMPT : Action.NONE;
    }

    private RestartPolicy() {}
}
