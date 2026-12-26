package org.example.consent.submission;

/** The signature as the tablet sends it. The image is Base64 text. */
public class SignaturePayload {
    private String signerName;
    private String format;
    private String imageBase64;
    /** How it was written (biometric). Only kept when the deployment allows it; see {@link SignatureDynamicsPolicy}. */
    private SignatureDynamics dynamics;

    public String getSignerName() { return signerName; }
    public void setSignerName(String signerName) { this.signerName = signerName; }
    public String getFormat() { return format; }
    public void setFormat(String format) { this.format = format; }
    public String getImageBase64() { return imageBase64; }
    public void setImageBase64(String imageBase64) { this.imageBase64 = imageBase64; }
    public SignatureDynamics getDynamics() { return dynamics; }
    public void setDynamics(SignatureDynamics dynamics) { this.dynamics = dynamics; }
}
