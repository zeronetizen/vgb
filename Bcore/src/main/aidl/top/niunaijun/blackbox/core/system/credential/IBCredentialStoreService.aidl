package top.niunaijun.blackbox.core.system.credential;

// Body-side credential store. Guest processes forward standard
// public-key credential requests here; entries and key material
// stay in the body process and never return to the guest.
interface IBCredentialStoreService {
    // Returns registration response JSON, or an error JSON object
    // with "error" and "message" fields.
    String createCredential(String guestPackage, int userId,
                            String requestJson, String origin);

    // Returns assertion response JSON, or an error JSON object.
    String getCredential(String guestPackage, int userId,
                         String requestJson, String origin);

    // Masked entry list JSON for management screens.
    String listEntries(String rpId);

    boolean deleteEntry(String credentialId);
}
