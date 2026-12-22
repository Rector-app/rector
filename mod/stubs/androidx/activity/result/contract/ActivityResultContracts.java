package androidx.activity.result.contract;
public final class ActivityResultContracts {
    public static class OpenMultipleDocuments extends ActivityResultContract<String[], java.util.List<android.net.Uri>> {
        public OpenMultipleDocuments() { }
    }
    public static class OpenDocument extends ActivityResultContract<String[], android.net.Uri> {
        public OpenDocument() { }
    }
    public static class CreateDocument extends ActivityResultContract<String, android.net.Uri> {
        public CreateDocument(String mimeType) { }
    }
    public static class TakePicture extends ActivityResultContract<android.net.Uri, Boolean> {
        public TakePicture() { }
    }
}
