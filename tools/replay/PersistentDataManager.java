package com.skbprofitracker.utils.data;

import com.skbprofitracker.environment.Environment;

public final class PersistentDataManager {
    public static final PersistentDataManager INSTANCE = new PersistentDataManager();
    private SkbData data = new SkbData();

    public SkbData getActiveData() {
        return data;
    }

    public void markDirty(Environment environment) {
    }

    public void reset() {
        data = new SkbData();
    }
}

