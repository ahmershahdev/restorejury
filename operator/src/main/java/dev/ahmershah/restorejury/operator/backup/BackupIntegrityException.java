package dev.ahmershah.restorejury.operator.backup;

import java.io.IOException;

public class BackupIntegrityException extends IOException {

	public BackupIntegrityException() {
		super("Backup SHA-256 checksum does not match");
	}

}
