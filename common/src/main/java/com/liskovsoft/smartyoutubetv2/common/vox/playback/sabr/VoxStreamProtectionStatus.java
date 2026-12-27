package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import com.newtube.sabr.proto.videostreaming.StreamProtectionStatus;

/**
 * Typed StreamProtectionStatus / PoToken status contract.
 * Synthetic tokens only; zero token minting, challenge bypass, or credential copying.
 */
public final class VoxStreamProtectionStatus {
    public enum Status {
        UNKNOWN(0),
        OK(1),
        ATTESTATION_PENDING(2),
        ATTESTATION_REQUIRED(3);

        public final int protoValue;

        Status(int protoValue) {
            this.protoValue = protoValue;
        }

        public static Status fromProtoValue(int value) {
            for (Status s : values()) {
                if (s.protoValue == value) {
                    return s;
                }
            }
            return UNKNOWN;
        }
    }

    public final Status status;
    public final int maxRetries;

    public VoxStreamProtectionStatus(Status status, int maxRetries) {
        this.status = status;
        this.maxRetries = Math.max(0, maxRetries);
    }

    public static VoxStreamProtectionStatus fromProto(StreamProtectionStatus proto) {
        Status mapped = Status.fromProtoValue(proto.getStatusValue());
        int retries = proto.hasMaxRetries() ? proto.getMaxRetries() : 0;
        return new VoxStreamProtectionStatus(mapped, retries);
    }

    public boolean isTerminal() {
        return status == Status.ATTESTATION_REQUIRED;
    }
}
