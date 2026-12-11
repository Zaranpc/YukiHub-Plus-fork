package com.yuki.yukihub.model;

public enum EngineType {
    AUTO("Auto"),
    KIRIKIRI("Kirikiri"),
    ONS("ONScripter"),
    TYRANO("Tyrano"),
    ARTEMIS("Artemis"),
    FVP("FVP"),
    /** Siglus 引擎（siglus_rs）：标准 Scene.pck + Gameexe.dat/ini。 */
    SIGLUS("Siglus"),
    /** Ethornell / BGI 引擎（ethornell-rs）：BGI.gdb/hvl + *.arc（BURIKO ARC20）。 */
    ETHORNELL("Ethornell"),
    WINLATOR("Winlator"),
    PC("PC"),
    GAMEHUB("GameHub"),
    PSP("PSP"),
    ANDROID("Android"),
    UNKNOWN("Unknown");

    private final String displayName;

    EngineType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public static EngineType fromString(String value) {
        if (value == null) return UNKNOWN;
        for (EngineType type : values()) {
            if (type.name().equalsIgnoreCase(value) || type.displayName.equalsIgnoreCase(value)) {
                return type;
            }
        }
        return UNKNOWN;
    }
}
