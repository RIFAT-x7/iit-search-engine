package edu.du.iit.spl1.docworker.protocol;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

public final class Frame {
    public static final int MAGIC = 0x444F4357; // ASCII DOCW
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 10;
    public static final int MAX_INPUT = 1_048_576;
    public static final int MAX_UNITS = 200_000;
    public static final int MAX_PAYLOAD = 600_000;
    public static final int MAX_STDERR = 16_384;
    public static final int MAX_DISCOVERY = 4096;

    public enum Status {
        OK(0), INPUT_LIMIT(1), INVALID_INPUT(2), PARSER_FAILURE(3), OUTPUT_LIMIT(4),
        CLEANUP_FAILURE(5), INVALID_OPTIONS(6), INVALID_SELECTION(7), DISCOVERED(8),
        CONVERSION_FAILURE(9), CANDIDATE_LIMIT(10), PROTOCOL_FAILURE(-1), CHILD_PROCESS_FAILURE(-1), TIMEOUT(-1);

        final int wireCode;

        Status(int wireCode) {
            this.wireCode = wireCode;
        }

        boolean hasPayload() { return this == OK || this == DISCOVERED; }
    }

    public record Result(Status status, String text) {
        public static Result failed(Status status) {
            return new Result(status, null);
        }
    }

    public static byte[] encode(String text) throws CharacterCodingException {
        ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text));
        byte[] payload = new byte[encoded.remaining()];
        encoded.get(payload);
        return payload;
    }

    public static void write(OutputStream output, Status status, byte[] payload) throws IOException {
        if (status.wireCode < 0 || payload.length > MAX_PAYLOAD
                || status == Status.DISCOVERED && payload.length > MAX_DISCOVERY
                || (status.hasPayload() ? payload.length == 0 : payload.length != 0)) {
            throw new IllegalArgumentException("Invalid outgoing record");
        }
        DataOutputStream data = new DataOutputStream(output);
        data.writeInt(MAGIC);
        data.writeByte(VERSION);
        data.writeByte(status.wireCode);
        data.writeInt(payload.length);
        data.write(payload);
        data.flush();
    }

    public static Result read(byte[] bytes, int count) {
        if (count < HEADER_BYTES) {
            return Result.failed(Status.PROTOCOL_FAILURE);
        }
        ByteBuffer record = ByteBuffer.wrap(bytes, 0, count);
        if (record.getInt() != MAGIC || Byte.toUnsignedInt(record.get()) != VERSION) {
            return Result.failed(Status.PROTOCOL_FAILURE);
        }
        int code = Byte.toUnsignedInt(record.get());
        int length = record.getInt();
        if (length < 0 || length > MAX_PAYLOAD || length != record.remaining()) {
            return Result.failed(Status.PROTOCOL_FAILURE);
        }
        for (Status status : Status.values()) {
            if (status.wireCode != code) {
                continue;
            }
            if (!status.hasPayload()) {
                return Result.failed(length == 0 ? status : Status.PROTOCOL_FAILURE);
            }
            if (length == 0 || status == Status.DISCOVERED && length > MAX_DISCOVERY) {
                return Result.failed(Status.PROTOCOL_FAILURE);
            }
            try {
                String text = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(record).toString();
                return text.length() <= MAX_UNITS
                        ? new Result(status, text) : Result.failed(Status.OUTPUT_LIMIT);
            } catch (CharacterCodingException e) {
                return Result.failed(Status.PROTOCOL_FAILURE);
            }
        }
        return Result.failed(Status.PROTOCOL_FAILURE);
    }
}
