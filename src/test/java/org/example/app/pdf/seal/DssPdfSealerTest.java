package org.example.app.pdf.seal;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.example.app.pdf.pdfbox.PdfBoxConsentRenderer;
import org.example.app.pdf.pdfbox.PdfBoxConsentRendererTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

/** Needs PDFBox, DSS and BouncyCastle. Uses a throw-away self-signed certificate; no time stamp server. */
@DisplayName("DssPdfSealer: PAdES seal on a PDF")
class DssPdfSealerTest {

    static File selfSignedKeystore(char[] password) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        X500Name name = new X500Name("CN=Test Seal, O=Testhausen Klinik, C=DE");
        Date from = new Date(System.currentTimeMillis() - 60_000), to = new Date(System.currentTimeMillis() + 86_400_000L);
        X509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(System.nanoTime()), from, to, name, kp.getPublic());
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(b.build(new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate())));
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry("seal", kp.getPrivate(), password, new java.security.cert.Certificate[]{cert});
        File f = File.createTempFile("seal-test", ".p12");
        f.deleteOnExit();
        try (FileOutputStream out = new FileOutputStream(f)) { ks.store(out, password); }
        return f;
    }

    @Test
    @DisplayName("the sealed PDF has one signature, keeps the original bytes in front, and opens normally")
    void seals() throws Exception {
        char[] pw = "changeit".toCharArray();
        byte[] raw = new PdfBoxConsentRenderer().render(PdfBoxConsentRendererTest.model(2));
        PdfSealer.Result r = new DssPdfSealer(selfSignedKeystore(pw), pw, "seal", null).seal(raw, "Einwilligung 123");
        assertTrue(r.sealed());
        assertTrue(r.description().contains("PAdES-B-B"));
        assertTrue(r.pdf().length > raw.length);
        assertArrayEquals(raw, Arrays.copyOf(r.pdf(), raw.length), "the seal is an incremental update: the original content is untouched");
        try (PDDocument doc = PDDocument.load(r.pdf())) {
            assertEquals(1, doc.getSignatureDictionaries().size());
            assertEquals("ETSI.CAdES.detached", doc.getSignatureDictionaries().get(0).getSubFilter());
            assertEquals("Einwilligung 123", doc.getSignatureDictionaries().get(0).getReason());
        }
    }

    @Test
    @DisplayName("a wrong keystore password is an error, not an unsealed PDF")
    void wrongPassword() throws Exception {
        File ks = selfSignedKeystore("right".toCharArray());
        byte[] raw = new PdfBoxConsentRenderer().render(PdfBoxConsentRendererTest.model(1));
        assertThrows(RuntimeException.class, () -> new DssPdfSealer(ks, "wrong".toCharArray(), null, null).seal(raw, "x"));
    }

    @Test
    @DisplayName("without a certificate the PDF stays as it is and says it is not sealed")
    void noSealer() {
        byte[] pdf = {1, 2, 3};
        PdfSealer.Result r = new NoPdfSealer().seal(pdf, "x");
        assertFalse(r.sealed());
        assertArrayEquals(pdf, r.pdf());
    }
}
