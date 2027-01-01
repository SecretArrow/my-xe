package com.secretarrow.myxe.core.work;

public enum RunType {
    FAUCET("Faucet"),
    SEND("Send");

    public final String label;

    RunType(String label) {
        this.label = label;
    }
}
