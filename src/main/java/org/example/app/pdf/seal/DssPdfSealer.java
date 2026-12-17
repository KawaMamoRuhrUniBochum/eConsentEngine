package org.example.app.pdf.seal;

import eu.europa.esig.dss.enumerations.DigestAlgorithm;
import eu.europa.esig.dss.enumerations.SignatureLevel;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.model.InMemoryDocument;
import eu.europa.esig.dss.model.SignatureValue;
import eu.europa.esig.dss.model.ToBeSigned;
import eu.europa.esig.dss.pades.PAdESSignatureParameters;
import eu.europa.esig.dss.pades.signature.PAdESService;
import eu.europa.esig.dss.service.tsp.OnlineTSPSource;
import eu.europa.esig.dss.token.DSSPrivateKeyEntry;
import eu.europa.esig.dss.token.Pkcs12SignatureToken;
import eu.europa.esig.dss.validation.CommonCertificateVerifier;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.KeyStore;

/**
 * Seals a PDF with the institution's certificate as a PAdES signature (PAdES-B-B, or PAdES-B-T when a time
 * stamp server is configured). Uses the EU's DSS library. The seal makes any later change to the PDF visible
 * in every PDF reader.
 */
public class DssPdfSealer implements PdfSealer {

    private final File keystore;
    private final char[] password;
    private final String alias;
    private final String tsaUrl;

    /**
     * @param keystore PKCS#12 file with the certificate and private key
     * @param alias the key to use, or null/blank for the first one
     * @param tsaUrl URL of an RFC 3161 time stamp server, or null/blank for none
     */
    public DssPdfSealer(File keystore, char[] password, String alias, String tsaUrl) {
        this.keystore = keystore;
        this.password = password.clone();
        this.alias = alias == null || alias.isBlank() ? null : alias.trim();
        this.tsaUrl = tsaUrl == null || tsaUrl.isBlank() ? null : tsaUrl.trim();
    }

    @Override
    public Result seal(byte[] pdf, String reason) {
        try (Pkcs12SignatureToken token = new Pkcs12SignatureToken(keystore, new KeyStore.PasswordProtection(password))) {
            DSSPrivateKeyEntry key = alias != null ? token.getKey(alias) : token.getKeys().get(0);
            if (key == null) throw new IllegalStateException("No key" + (alias != null ? " with alias " + alias : "") + " in " + keystore);

            boolean stamped = tsaUrl != null;
            PAdESSignatureParameters params = new PAdESSignatureParameters();
            params.setSignatureLevel(stamped ? SignatureLevel.PAdES_BASELINE_T : SignatureLevel.PAdES_BASELINE_B);
            params.setDigestAlgorithm(DigestAlgorithm.SHA256);
            params.setSigningCertificate(key.getCertificate());
            params.setCertificateChain(key.getCertificateChain());
            params.setReason(reason);
            if (stamped) params.setContentSize(30000); // room for the time stamp token

            PAdESService service = new PAdESService(new CommonCertificateVerifier());
            if (stamped) service.setTspSource(new OnlineTSPSource(tsaUrl));

            DSSDocument in = new InMemoryDocument(pdf, "consent.pdf");
            ToBeSigned toBeSigned = service.getDataToSign(in, params);
            SignatureValue value = token.sign(toBeSigned, params.getDigestAlgorithm(), key);
            DSSDocument signed = service.signDocument(in, params, value);
            try (var stream = signed.openStream()) {
                byte[] out = stream.readAllBytes();
                return new Result(out, true, (stamped ? "PAdES-B-T seal with time stamp" : "PAdES-B-B seal without time stamp")
                        + ", certificate " + key.getCertificate().getCertificate().getSubjectX500Principal().getName());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
