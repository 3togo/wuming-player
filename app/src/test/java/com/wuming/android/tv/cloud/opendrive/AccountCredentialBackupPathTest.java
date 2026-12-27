package com.wuming.android.tv.cloud.opendrive;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class AccountCredentialBackupPathTest {
    private final java.io.File folder = new java.io.File("/sdcard/無名/credentials");

    @Test public void exportFilenameUsesTimestampToSeconds() {
        String name = AccountCredentialBackup.suggestFilename();
        org.junit.Assert.assertTrue(name.matches("無名-credentials-[0-9]{8}-[0-9]{6}\\.tvbox-credentials\\.json"));
    }

    @Test public void relativePathsUseCredentialDirectory() {
        assertEquals("/sdcard/無名/credentials/backup.json", AccountCredentialBackup.resolve("backup.json", folder).getPath());
        assertEquals("/sdcard/無名/credentials/Download/backup.json", AccountCredentialBackup.resolve("Download/backup.json", folder).getPath());
    }

    @Test public void storagePrefixesAreNotDuplicated() {
        assertEquals("/sdcard/backup.json", AccountCredentialBackup.resolve("sdcard/backup.json", folder).getPath());
        assertEquals("/sdcard/backup.json", AccountCredentialBackup.resolve("/sdcard/backup.json", folder).getPath());
        assertEquals("/storage/emulated/0/backup.json", AccountCredentialBackup.resolve(" /storage/emulated/0/backup.json ", folder).getPath());
    }

    @Test(expected = IllegalArgumentException.class) public void emptyPathIsRejected() {
        AccountCredentialBackup.resolve(" ", folder);
    }

    @Test(expected = IllegalArgumentException.class) public void documentUriIsNotALocalPath() {
        AccountCredentialBackup.resolve("content://documents/backup.json", folder);
    }
}
