package dev.ahmershah.restorejury.operator.backup;

import java.io.IOException;

public class BackupIntegrityException extends IOException {

	public BackupIntegrityException() {
		this("Backup SHA-256 checksum does not match");
	}

	public BackupIntegrityException(String message) {
		super(message);
	}

}
