package com.consultingjoe.nfcinitializer;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.Consumer;

final class CardProgrammer {
    // NT3H2111/2211 datasheet, table 22. Match the complete 1K version response.
    private static final byte[] VERSION_1K = bytes(0x00, 0x04, 0x04, 0x05, 0x02, 0x02, 0x13, 0x03);
    // NXP AN11786, table 2, recommends this Type 2 layout for broad compatibility.
    private static final byte[] CAPABILITY = bytes(0xE1, 0x10, 0x6D, 0x00);
    private static final byte[] UNSET_CAPACITY = bytes(0xE1, 0x10, 0x00, 0x00);
    private static final byte[] EMPTY_NDEF = bytes(0x03, 0x00, 0xFE, 0x00);
    private static final int CAPABILITY_PAGE = 3;
    private static final int FIRST_DATA_PAGE = 4;
    private static final int PAGE_BYTES = 4;

    enum Step {
        IDENTIFY("Identifying card"),
        INITIALIZE("Initializing NDEF"),
        CAPACITY("Setting and verifying capacity"),
        WRITE("Writing website"),
        VERIFY("Reading back website");

        final String label;

        Step(String label) {
            this.label = label;
        }
    }

    enum Result {
        PROGRAMMED, ALREADY_PROGRAMMED
    }

    interface Transceiver {
        byte[] exchange(byte[] command) throws IOException;
    }

    static final class Rejected extends IOException {
        Rejected(String message) {
            super(message);
        }
    }

    private final Transceiver tag;

    CardProgrammer(Transceiver tag) {
        this.tag = tag;
    }

    Result program(byte[] ndef, Consumer<Step> progress) throws IOException {
        if (ndef.length == 0 || ndef.length >= 255) {
            throw new IllegalArgumentException("Expected a short NDEF message.");
        }
        int usedBytes = 2 + ndef.length + 1;
        byte[] record = new byte[((usedBytes + PAGE_BYTES - 1) / PAGE_BYTES) * PAGE_BYTES];
        record[0] = 0x03;
        record[1] = (byte) ndef.length;
        System.arraycopy(ndef, 0, record, 2, ndef.length);
        record[usedBytes - 1] = (byte) 0xFE;
        int lastPage = FIRST_DATA_PAGE + record.length / PAGE_BYTES - 1;
        if (lastPage > 15) {
            throw new IllegalArgumentException("The website record must fit in pages 4 through 15.");
        }

        progress.accept(Step.IDENTIFY);
        if (!Arrays.equals(VERSION_1K, tag.exchange(bytes(0x60)))) {
            throw new Rejected("This card is not an NTAG I²C plus 1K.");
        }
        // The session NC_REG reports active SRAM mirroring. This batch writes EEPROM.
        int ncReg = readPages(0xEC, 0xEC)[0] & 0xFF;
        if ((ncReg & 0x42) != 0) {
            throw new Rejected("The card has SRAM mirroring or pass-through enabled.");
        }
        byte[] header = readPages(2, CAPABILITY_PAGE);
        byte[] capacity = Arrays.copyOfRange(header, PAGE_BYTES, 2 * PAGE_BYTES);
        boolean setCapacity = !Arrays.equals(capacity, CAPABILITY);
        if (setCapacity && !Arrays.equals(capacity, UNSET_CAPACITY) && !allZero(capacity)) {
            throw new Rejected("The card has a different capacity or access mode.");
        }

        byte[] firstPage = readPages(FIRST_DATA_PAGE, FIRST_DATA_PAGE);
        if (!setCapacity && firstPage[0] == 0x03 && firstPage[1] != 0) {
            byte[] existing = readPages(FIRST_DATA_PAGE, lastPage);
            if (matchesRecord(record, existing, usedBytes)) {
                return Result.ALREADY_PROGRAMMED;
            }
            throw new Rejected("This card already contains a different NDEF message.");
        }
        // Factory user pages have undefined contents. A blank Capability Container identifies
        // the factory provisioning path, even when those pages contain nonzero bytes.
        if (!setCapacity && !allZero(firstPage) && !(firstPage[0] == 0x03 && firstPage[1] == 0)) {
            throw new Rejected("This card has an existing NFC data layout.");
        }

        int lockBits = (header[2] & 0xFF) | ((header[3] & 0xFF) << 8);
        int firstWritePage = setCapacity ? CAPABILITY_PAGE : FIRST_DATA_PAGE;
        int pagesToWrite = (1 << (lastPage + 1)) - (1 << firstWritePage);
        if ((lockBits & pagesToWrite) != 0) {
            throw new Rejected("One or more pages needed for programming are locked.");
        }

        progress.accept(Step.INITIALIZE);
        if (!Arrays.equals(firstPage, EMPTY_NDEF)) {
            writePage(FIRST_DATA_PAGE, EMPTY_NDEF, 0);
            verifyPage(FIRST_DATA_PAGE, EMPTY_NDEF);
        }

        progress.accept(Step.CAPACITY);
        if (setCapacity) {
            writePage(CAPABILITY_PAGE, CAPABILITY, 0);
        }
        verifyPage(CAPABILITY_PAGE, CAPABILITY);

        // Keep the NDEF length at zero until the entire payload is on the card. A card
        // removed mid-write can be tapped again without exposing an incomplete URL.
        progress.accept(Step.WRITE);
        for (int page = FIRST_DATA_PAGE + 1; page <= lastPage; page++) {
            writePage(page, record, (page - FIRST_DATA_PAGE) * PAGE_BYTES);
        }
        writePage(FIRST_DATA_PAGE, record, 0);

        progress.accept(Step.VERIFY);
        verifyPage(CAPABILITY_PAGE, CAPABILITY);
        byte[] readBack = readPages(FIRST_DATA_PAGE, lastPage);
        if (!matchesRecord(record, readBack, usedBytes)) {
            throw new IOException("The website read back from the card did not match.");
        }
        return Result.PROGRAMMED;
    }

    private byte[] readPages(int first, int last) throws IOException {
        byte[] response = tag.exchange(bytes(0x3A, first, last));
        if (response.length != (last - first + 1) * PAGE_BYTES) {
            throw new IOException("The card did not return the requested pages.");
        }
        return response;
    }

    private void writePage(int page, byte[] data, int offset) throws IOException {
        byte[] command = bytes(0xA2, page, 0, 0, 0, 0);
        System.arraycopy(data, offset, command, 2, PAGE_BYTES);
        byte[] response = tag.exchange(command);
        if (response.length != 1 || response[0] != 0x0A) {
            throw new IOException("The card rejected a page write.");
        }
    }

    private void verifyPage(int page, byte[] expected) throws IOException {
        if (!Arrays.equals(expected, readPages(page, page))) {
            throw new IOException("Page read-back did not match the write.");
        }
    }

    private static boolean matchesRecord(byte[] expected, byte[] actual, int usedBytes) {
        // Compare the complete TLV and message. Padding after the terminator is immaterial.
        return Arrays.equals(Arrays.copyOf(expected, usedBytes), Arrays.copyOf(actual, usedBytes));
    }

    private static boolean allZero(byte[] data) {
        for (byte value : data) {
            if (value != 0) {
                return false;
            }
        }
        return true;
    }

    private static byte[] bytes(int... values) {
        byte[] data = new byte[values.length];
        for (int index = 0; index < values.length; index++) {
            data[index] = (byte) values[index];
        }
        return data;
    }
}
