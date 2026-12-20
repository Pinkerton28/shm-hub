# ViewModel создается рефлексией через AndroidViewModelFactory.
-keep class dev.pinkerton.shmhub.ShmConnection {
    <init>(android.app.Application);
}

# Сохраняем имена enum-классов и констант для SharedPreferences, DownloadStore, valueOf и rememberSaveable.
-keep enum dev.pinkerton.shmhub.* {
    *;
}
