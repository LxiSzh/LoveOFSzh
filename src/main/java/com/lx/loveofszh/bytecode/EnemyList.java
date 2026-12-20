package com.lx.loveofszh.bytecode;


public final class EnemyList {


    public static volatile String[] ENEMY_PREFIXES = new String[0];


    public static final String[] WHITELIST_PREFIXES = {
            "com.lx.loveofszh.",
            "com.lx.obf."
    };

    private EnemyList() {
    }
}
