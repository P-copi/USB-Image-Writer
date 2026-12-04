# Safe Move acceptance gate
Until all copy acceptance tests pass, keep copy-only behavior. Use disposable fixtures, not real backups.
1. Upload and download multiple files with mixed sizes, including zero-byte files.
2. Preserve nested Thai names and empty directories; compare manifests and SHA-256 for every file.
3. Existing destination names: fail without overwrite or source deletion.
4. Cancel mid-transfer: preserve sources, existing destinations and report partial cleanup.
5. Disconnect network: fail safely; no deletion.
6. Safe Move design: immutable planned manifest, full destination readback, revalidate source and destination before deletion, explicit confirmation listing exact paths; never recursive blind deletion; only remove empty directories after files; report partial deletion failures; no automatic deletion on restart.
7. Test source mutation, destination mutation, cancellation, permission failures and collisions before enabling destructive actions.
SMB and SAF do not provide a cross-device atomic move; metadata checks alone are insufficient. No destructive implementation in this checkpoint.
