package com.limelight.vr;

/** Produces head orientation samples from the phone's sensors. */
public interface PoseSource {
    interface Listener {
        /**
         * Called on the sensor thread for every new orientation.
         *
         * @param qXyzw        device-to-world rotation, Android rotation vector order and frame
         * @param linearAccel  device-frame acceleration without gravity (m/s^2), or null
         * @param timestampNs  sensor timestamp (CLOCK_BOOTTIME on Android)
         */
        void onPose(float[] qXyzw, float[] linearAccel, long timestampNs);
    }

    /** @return false if the sensors this source needs are missing */
    boolean start(Listener listener);

    void stop();

    /** Short description for logs, e.g. "GAME_ROTATION_VECTOR @ 400 Hz". */
    String describe();
}
