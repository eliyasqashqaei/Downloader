package com.eliyas.universaldownloader;

import android.app.Application;

/**
 * Starts preparing the download engine as soon as the app process starts, even when
 * the process is started by the Android Share menu. By the time the user has picked
 * options and pressed Download, the engine is normally ready.
 */
public class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        Downloader.warmUpAsync(this);
    }
}
