package org.pwport.pacificwarriors;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

/**
 * Tilt to fly. Turn the device like a steering wheel (or drop one side) to
 * bank; tip the top away to dive and toward you to climb, like a flight stick.
 * Angles are measured from wherever the device was at the last re-center.
 *
 * Uses the game rotation vector: gyroscope and accelerometer fused, no compass.
 */
final class TiltSteering implements SensorEventListener {
    interface Listener { void onStick(float x, float y); }

    private final Prefs prefs;
    private final SensorManager sensors;
    private final Sensor sensor;
    private final Display display;
    private final float[] matrix = new float[9];
    private boolean needCenter = true, running;
    private float roll, pitch, roll0, pitch0, x, y;
    Listener preview;

    @SuppressWarnings("deprecation")
    TiltSteering(Context c, Prefs prefs) {
        this.prefs = prefs;
        sensors = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        display = ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay();
        Sensor s = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        if (s == null) s = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (s == null) s = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        if (s == null) s = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        sensor = s;
    }

    boolean available() { return sensor != null; }

    void start() {
        if (sensor != null && !running) running = sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME);
        needCenter = true;
    }

    void stop() {
        if (running) sensors.unregisterListener(this);
        running = false;
        x = y = 0;
        Native.setStick(0, 0);
    }

    /** The way the device is held right now becomes straight and level. */
    void center() {
        needCenter = true;
        x = y = 0;
        Native.setStick(0, 0);
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        float ux, uy, uz;   // "up", in the device's own axes
        int type = e.sensor.getType();
        if (type == Sensor.TYPE_GAME_ROTATION_VECTOR || type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(matrix, e.values);
            ux = matrix[6]; uy = matrix[7]; uz = matrix[8];
        } else {
            float n = (float) Math.sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]);
            if (n < 1) return;
            ux = e.values[0] / n; uy = e.values[1] / n; uz = e.values[2] / n;
        }
        float sx, sy;       // the same, along the screen's right and up
        switch (display.getRotation()) {
            case Surface.ROTATION_90:  sx = -uy; sy = ux;  break;
            case Surface.ROTATION_180: sx = -ux; sy = -uy; break;
            case Surface.ROTATION_270: sx = uy;  sy = -ux; break;
            default:                   sx = ux;  sy = uy;
        }
        roll = (float) Math.toDegrees(-Math.atan2(sx, Math.hypot(sy, uz)));   // + = right side down
        pitch = (float) Math.toDegrees(Math.atan2(uz, sy));                    // + = top tipped away
        if (needCenter) {
            roll0 = roll;
            pitch0 = pitch;
            needCenter = false;
        }
        float tx = shape(wrap(roll - roll0), 30f * 100 / prefs.turnSensitivity());
        float ty = shape(-wrap(pitch - pitch0), 25f * 100 / prefs.pitchSensitivity());
        if (prefs.invertTurn()) tx = -tx;
        if (prefs.invertPitch()) ty = -ty;
        float keep = prefs.smoothing() / 100f;
        x += (1 - keep) * (tx - x);
        y += (1 - keep) * (ty - y);
        if (prefs.tilt()) Native.setStick(x, y);   // otherwise the joystick's, or nobody's
        if (preview != null) preview.onStick(x, y);
    }

    private static float wrap(float degrees) {
        while (degrees > 180) degrees -= 360;
        while (degrees < -180) degrees += 360;
        return degrees;
    }

    /** degrees from center to stick position: dead zone, then a curve that is
     *  gentler near the middle the higher "softness" is */
    private float shape(float degrees, float full) {
        float dead = prefs.deadZone();
        float a = Math.abs(degrees);
        if (a <= dead) return 0;
        float v = Math.min(1f, (a - dead) / Math.max(1f, full - dead));
        float k = prefs.softness() / 100f;
        v = (1 - k) * v + k * v * v * v;
        return degrees < 0 ? -v : v;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
