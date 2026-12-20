package org.example.app.patient;

import javax.net.ssl.SSLSocketFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Patient search over HL7 v2 with MLLP framing (0x0B message 0x1C 0x0D), for example against a Mirth Connect or Nexus IS channel
 * that answers the QBP^Q22 query from the hospital information system. One connection per search.
 */
public class MllpPatientLookup implements PatientLookup {
    private static final int START = 0x0B, END1 = 0x1C, END2 = 0x0D;
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    private final PatientSettings s;
    private final Clock clock;
    private final Supplier<String> ids;

    public MllpPatientLookup(PatientSettings settings, Clock clock) { this(settings, clock, () -> UUID.randomUUID().toString().replace("-", "").substring(0, 20)); }

    public MllpPatientLookup(PatientSettings settings, Clock clock, Supplier<String> ids) { this.s = settings; this.clock = clock; this.ids = ids; }

    @Override
    public String describe() { return "HL7 v2 (MLLP" + (s.tls() ? ", TLS" : "") + ") " + s.host() + ":" + s.port(); }

    @Override
    public List<PatientRecord> search(PatientQuery q) {
        q.check();
        String message = Hl7.buildQuery(q, s, ids.get(), LocalDateTime.now(clock));
        String answer = exchange(message);
        return Hl7.parseResponse(answer, s).patients();
    }

    /** Sends one framed message and returns the framed answer without the frame. */
    String exchange(String message) {
        int ms = (int) Math.max(1, s.timeout().toMillis());
        try (Socket socket = open(ms)) {
            socket.setSoTimeout(ms);
            OutputStream out = socket.getOutputStream();
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(START);
            frame.write(message.getBytes(s.charset()));
            frame.write(END1);
            frame.write(END2);
            out.write(frame.toByteArray());
            out.flush();
            return readFrame(socket.getInputStream());
        } catch (java.net.SocketTimeoutException e) {
            throw new PatientLookupException("The hospital system did not answer in time (" + s.timeout().toSeconds() + " s)", e);
        } catch (IOException e) {
            throw new PatientLookupException("The hospital system cannot be reached (" + s.host() + ":" + s.port() + ")", e);
        }
    }

    private Socket open(int ms) throws IOException {
        Socket plain = new Socket();
        try {
            plain.connect(new InetSocketAddress(s.host(), s.port()), ms);
            if (!s.tls()) return plain;
            return ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(plain, s.host(), s.port(), true);
        } catch (IOException e) {
            try { plain.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    private String readFrame(InputStream in) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        boolean started = false;
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b < 0) throw new PatientLookupException("The hospital system closed the connection without a complete answer");
            if (!started) { if (b == START) started = true; continue; }
            if (prev == END1 && b == END2) {
                byte[] all = body.toByteArray();
                return new String(all, 0, all.length - 1, s.charset()); // the last byte stored is 0x1C
            }
            body.write(b);
            prev = b;
            if (body.size() > MAX_BYTES) throw new PatientLookupException("The answer of the hospital system is too large");
        }
    }
}
