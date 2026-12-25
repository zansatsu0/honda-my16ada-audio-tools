package io.github.zansatsu0.hondadsp;

import java.util.HashMap;
import java.util.Map;

/**
 * Authoritative Honda MY16ADA Vehicle Customization catalog extracted directly from
 * DaSettings.apk (VehicleSettingDataControl + resources.arsc) and cross-verified
 * against /vendor/etc/vehiclesetting/vehicle_customize_config.xml (0 range mismatches).
 *
 * All ECU values (CustomizeSettingData.mValue) are 1-based: value 1..N maps to options[val - 1].
 * Category factory-reset items ('Default') and TPMS calibration are flagged as protected
 * so they cannot be triggered accidentally by a single tap.
 */
public final class CustomizeCatalog {
    private CustomizeCatalog() {}

    public static final class Entry {
        public final String title;
        public final String[] options; // 1-based: val 1 -> options[0]
        public final boolean protectedAction;
        Entry(String title, String[] options, boolean protectedAction) {
            this.title = title;
            this.options = options;
            this.protectedAction = protectedAction;
        }
    }

    public static String categoryName(int cat) {
        switch (cat) {
            case 0x01: return "TPMS";
            case 0x02: return "Honda Sensing / Driver Assist";
            case 0x03: return "Meter / Cluster";
            case 0x04: return "Seat / Driving Position";
            case 0x05: return "Keyless / Remote Start";
            case 0x06: return "Lighting";
            case 0x07: return "Door & Window Locks";
            case 0x08: return "Wipers";
            case 0x0A: return "Power Tailgate";
            case 0x0B: return "Drive Mode (IDS)";
            default: return String.format("Category 0x%02X", cat);
        }
    }

    private static final Map<Integer, Entry> CATALOG = new HashMap<Integer, Entry>();

    private static int key(int cat, int id) {
        return ((cat & 0xFF) << 8) | (id & 0xFF);
    }

    private static void put(int cat, int id, String title, boolean protectedAction, String... opts) {
        CATALOG.put(key(cat, id), new Entry(title, opts, protectedAction));
    }

    static {
        // Cat 0x01: TPMS (protected - use two-tap confirmation on Telemetry tab)
        put(0x01, 0x01, "TPMS Calibration", true, "Calibrate");

        // Cat 0x02
        put(0x02, 0x03, "Forward Collision Warning Distance", false, "Long", "Normal", "Short");
        put(0x02, 0x04, "Forward Collision Warning Distance", false, "Long", "Normal", "Short", "Off");
        put(0x02, 0x05, "Forward Collision Warning Distance", false, "Long", "Normal", "Short", "Off");
        put(0x02, 0x06, "Traffic Sign Recognition Function", false, "Resident Visualization ON", "Resident Visualization OFF");
        put(0x02, 0x07, "HSS ON/OFF Setting", false, "On", "Off");
        put(0x02, 0x08, "HSS function recovery condition (Distance driven)", false, "1667m", "1333m", "1167m", "1000m", "833m", "667m", "500m", "20m");
        put(0x02, 0x09, "HSS function recovery condition (passing SW fixed time)", false, "2.5s", "2.0s", "1.5s", "1.25s", "1.0s", "0.75s", "0.5s", "0.35s");
        put(0x02, 0x0A, "ACC Forward Vehicle Detect Beep", false, "On", "Off");
        put(0x02, 0x0B, "Reactive Force Pedal", false, "High Force", "Low Force", "ECON interlock");
        put(0x02, 0x0C, "IDA inter-vehicle control: inter-vehicle distance", false, "Long", "Middle", "Short");
        put(0x02, 0x0D, "Curve entry support speed setting", false, "SLOW", "Middle", "FAST");
        put(0x02, 0x0E, "IDA inter-vehicle maintenance functions ON/OFF", false, "On", "Off");
        put(0x02, 0x0F, "IDA curve entry function ON/OFF", false, "On", "Off");
        put(0x02, 0x11, "GV automatic display when going from reverse to forward", false, "Yes", "No");
        put(0x02, 0x12, "Camera video switching from reverse to forward", false, "No", "Yes");
        put(0x02, 0x13, "Screen display when MVC is turned on after IG ON", false, "GV", "Screen preceding IG OFF");
        put(0x02, 0x14, "Forward view screen after the camera system is turned on", false, "Ｆ・Ｇ", "Last screen", "ＦＢ", "ＳＶ");
        put(0x02, 0x15, "Side view screen after the camera system is turned on", false, "SV", "Last screen", "SWV");
        put(0x02, 0x16, "Rear view screen after the camera system is turned on", false, "R･G", "Last screen", "RW", "RV");
        put(0x02, 0x17, "Automatic camera display when slowing down", false, "Yes", "No");
        put(0x02, 0x18, "Ground view display when door mirrors are stored", false, "Storage change detected", "No storage change");
        put(0x02, 0x19, "Automatic deletion of parking guidelines", false, "3 minutes", "No restriction");
        put(0x02, 0x1A, "Side view display speed restriction", false, "Yes", "No (no restriction)");
        put(0x02, 0x1B, "Display screen for rear view full screen", false, "Wide", "Normal");
        put(0x02, 0x1C, "Ground view display when door mirrors are stored", false, "Storage change detected", "No storage change");
        put(0x02, 0x1D, "Set Parking Course (Right Parking. Start Point.X)", false);
        put(0x02, 0x1E, "Set Parking Course (Right Parking. Start Point.Y)", false);
        put(0x02, 0x1F, "Set Parking Course (Right Parking. Start Point.THETA)", false);
        put(0x02, 0x20, "Set Parking Course (Left Parking. Start Point.X)", false);
        put(0x02, 0x21, "Set Parking Course (Left Parking. Start Point.Y)", false);
        put(0x02, 0x22, "Set Parking Course (Left Parking. Start Point.THETA)", false);
        put(0x02, 0x23, "Set Parking Course (Parallel Right Parking. Start Point.X)", false);
        put(0x02, 0x24, "Set Parking Course (Parallel Right Parking. Start Point.Y)", false);
        put(0x02, 0x25, "Set Parking Course (Parallel Right Parking. Start Point.THETA)", false);
        put(0x02, 0x26, "Set Parking Course (Parallel Left Parking. Start Point.X)", false);
        put(0x02, 0x27, "Set Parking Course (Parallel Left Parking. Start Point.Y)", false);
        put(0x02, 0x28, "Set Parking Course (Parallel Left Parking. Start Point.THETA)", false);
        put(0x02, 0x29, "Clear Parking Course", true, "Right Parking", "Left Parking", "Parallel Right Parking", "Parallel Left Parking");
        put(0x02, 0x2A, "Night Vision: Guideline Display", false, "Yes", "No");
        put(0x02, 0x2B, "Night Vision: Automatic Video Switching", false, "Yes", "No");
        put(0x02, 0x2C, "Night Vision: Video Brightness Setting", false);
        put(0x02, 0x2D, "Night Vision: Video Contrast Setting", false);
        put(0x02, 0x2E, "Safe Driving Coach ON/OFF Function", false, "On", "Off");
        put(0x02, 0x2F, "Safe Driving Coach Individual Functions ON/OFF Function", false, "On", "Off");
        put(0x02, 0x31, "Blind Spot Info ON/OFF", false, "On", "Off");
        put(0x02, 0x32, "Blind Spot Info Brightness", false, "High", "Medium", "Low");
        put(0x02, 0x33, "BSI System Alarm ON/OFF", false, "On", "Off", "Unavailable");
        put(0x02, 0x34, "Blind Spot Info", false, "Audible and Visual Alert", "Visual Alert", "Off");
        put(0x02, 0x35, "CTM (BSI Radar Scheme) System ON/OFF", false, "On", "Off");
        put(0x02, 0x36, "Lane Keeping Assist Suspend Beep", false, "On", "Off");
        put(0x02, 0x37, "City Brake Active System", false, "On", "Off");
        put(0x02, 0x38, "CTBA System Alarm ON/OFF", false, "On", "Off");
        put(0x02, 0x39, "Start Information", false, "Normal", "Early", "Off");
        put(0x02, 0x3A, "Road Departure Mitigation Setting", false, "Normal", "Wide", "Warning Only");
        put(0x02, 0x3B, "ACC Function Setting with Interruption Predictor i-ACC Setting", false, "On", "Off");
        put(0x02, 0x3C, "Default", true, "Yes", "No");
        put(0x02, 0x3D, "Traffic Signal Information Driving Support - Drive Information Transmission", false, "Function ON - with Interrupt Display", "Function ON - No Interrupt Display", "Off");
        put(0x02, 0x3F, "Blind Spot Info", false, "Tactile and Visual Alert", "Visual Alert", "Off");
        put(0x02, 0x42, "Head-up Warning", false, "On", "Off");
        put(0x02, 0x43, "ACC Display Speed Unit", false, "mph", "km/h");

        // Cat 0x03
        put(0x03, 0x01, "Speed Alarm 1 Function", false, "On", "Off");
        put(0x03, 0x02, "Speed Alarm 1 Vehicle Speed Setting", false);
        put(0x03, 0x03, "Speed Alarm 2 Function", false, "On", "Off");
        put(0x03, 0x04, "Speed Alarm 2 Vehicle Speed Setting", false);
        put(0x03, 0x06, "Night Vision: Light Control", false, "100%", "80%", "60%", "40%");
        put(0x03, 0x07, "Night Vision: System Start-Up Settings", false, "MANUAL", "Auto");
        put(0x03, 0x08, "HUD Light Control", false);
        put(0x03, 0x09, "Language Selection", false, "English", "Français", "Español");
        put(0x03, 0x0A, "Language Selection", false, "English", "Français", "Español");
        put(0x03, 0x0C, "Language Selection", false, "中文", "English");
        put(0x03, 0x0D, "Language Selection", false, "English", "Français", "Español", "German", "Italian", "Português");
        put(0x03, 0x0E, "Language Selection", false, "Português", "English");
        put(0x03, 0x0F, "Language Selection", false, "English", "German", "Italian", "Français", "Español", "Português", "Dutch", "Danish", "Swedish", "Norwegian", "Finnish", "русский");
        put(0x03, 0x10, "Language Selection", false, "English", "German", "Italian", "Français", "Español", "Português", "Dutch", "Danish", "Swedish", "Norwegian", "Finnish", "русский", "Polish");
        put(0x03, 0x11, "Language Selection", false, "русский", "English");
        put(0x03, 0x12, "Warning Message", false, "ON", "OFF");
        put(0x03, 0x13, "Adjust Outside Temp. Display", false, "-3℃", "-2℃", "-1℃", "±0℃", "+1℃", "+2℃", "+3℃");
        put(0x03, 0x14, "Adjust Outside Temp. Display", false, "-5℉", "-4℉", "-3℉", "-2℉", "-1℉", "±0℉", "+1℉", "+2℉", "+3℉", "+4℉", "+5℉");
        put(0x03, 0x15, "Trip A & Average Fuel Economy A Refueling Interlock Reset", false, "Off", "On");
        put(0x03, 0x16, "Trip A & Average Power Consumption A Charging Interlock Reset", false, "Off", "On");
        put(0x03, 0x17, "Change Reset Conditions for Elapsed Time", false, "IG-OFF", "TRIP A RESET", "TRIP B RESET");
        put(0x03, 0x18, "\"Trip A\" Reset Timing", false, "When Refueled", "IGN Off", "Manually Reset");
        put(0x03, 0x19, "\"Trip B\" Reset Timing", false, "When Refueled", "IGN Off", "Manually Reset");
        put(0x03, 0x1A, "\"Trip A\" Reset Timing", false, "When Refueled", "When Charged", "IGN Off", "Manually Reset");
        put(0x03, 0x1B, "\"Trip B\" Reset Timing", false, "When Refueled", "When Charged", "IGN Off", "Manually Reset");
        put(0x03, 0x1C, "Select Drive Computer Display", false, "Instant fuel economy", "Average fuel economy", "Cruising distance", "Elapsed time", "Average speed");
        put(0x03, 0x1D, "Adjust Alarm Volume", false, "High", "Mid", "Low");
        put(0x03, 0x1E, "Compass Zone Settings", false);
        put(0x03, 0x1F, "WELCOME Scroll Duration", false, "0.1 seconds", "0.2 seconds");
        put(0x03, 0x20, "Initial Brightness Setting for Welcome Lights", false);
        put(0x03, 0x21, "Initial Brightness Setting for Welcome Lights", false);
        put(0x03, 0x22, "Welcome Light Settings", false, "On", "Off");
        put(0x03, 0x23, "REV Indicator", false, "On", "Off");
        put(0x03, 0x24, "ECO Indicator ON/OFF", false, "On", "Off");
        put(0x03, 0x25, "Change Units for Digital Speedometer Display", false, "Auto", "km/h", "mph");
        put(0x03, 0x27, "Stopwatch Function Settings", false, "On", "Off");
        put(0x03, 0x28, "Fuel Efficiency Backlight", false, "On", "Off");
        put(0x03, 0x29, "Fuel Efficiency Backlight Color", false, "Blue", "Violet", "Pink", "Red", "Amber", "Yellow", "Random");
        put(0x03, 0x2A, "Fuel Efficiency Backlight Color", false, "White", "Blue", "Violet", "Pink", "Red", "Amber", "Yellow", "Random");
        put(0x03, 0x2B, "CLOCK Function", false);
        put(0x03, 0x2C, "CLOCK Function", false, "12h", "24h", "Off");
        put(0x03, 0x2D, "Timed Charging Function", false, "On", "Off");
        put(0x03, 0x2E, "Timed Charging Mode", false, "Prioritize full charge", "Prioritize set time");
        put(0x03, 0x33, "SIL display settings", false, "On", "Off");
        put(0x03, 0x34, "Hold ECON Mode", false, "ON", "OFF");
        put(0x03, 0x35, "Smart Start Guidance Display", false, "On", "Off");
        put(0x03, 0x36, "Speed Display Unit", false, "km/h", "mph");
        put(0x03, 0x37, "Auto Engine Idle Stop Guidance Screens", false, "On", "Off");
        put(0x03, 0x38, "Turn By Turn Auto Display", false, "On", "Off");
        put(0x03, 0x3A, "Change Display Unit for HUD Digital Speedometer", false, "km/h", "mph");
        put(0x03, 0x3B, "Turn By Turn Auto Display", false, "On", "Off");
        put(0x03, 0x3C, "Language Selection", false, "العربية", "English");
        put(0x03, 0x3F, "Contents Change Sound ON/OFF", false, "On", "Off");
        put(0x03, 0x40, "New Message Notifications", false, "On", "Off");
        put(0x03, 0x41, "Select Wallpaper", false, "CLOCK", "IMAGE1", "IMAGE2", "IMAGE3");
        put(0x03, 0x43, "Delete Wallpaper", true, "IMAGE1", "IMAGE2", "IMAGE3");
        put(0x03, 0x44, "Select Drive Computer Display", false, "Instant fuel economy", "Average fuel economy", "Cruising distance", "Elapsed time", "Average speed");
        put(0x03, 0x45, "Opening Animation", false, "On", "Off");
        put(0x03, 0x46, "Background Color", false, "BLUE", "RED", "AMBER", "GRAY");
        put(0x03, 0x47, "Keyless Start Guidance Screens", false, "On", "Off");
        put(0x03, 0x48, "Turn by Turn Display", false, "On", "Off");
        put(0x03, 0x49, "Auto Engine Idle Stop Guidance Screens", false, "On", "Off");
        put(0x03, 0x4A, "Warning Message", false, "On", "Off");
        put(0x03, 0x4B, "Traffic Sign Recognition System Display", false, "On", "Off");
        put(0x03, 0x50, "Default", true, "Yes", "No");
        put(0x03, 0x52, "ECU Setting 0x03:0x52", false, "On", "Off");
        put(0x03, 0x54, "Reverse Alert Tone", false, "On", "Off");
        put(0x03, 0x55, "Tire Angle Monitor", false, "On", "Off");
        put(0x03, 0x56, "Display Speed Unit", false, "km/h", "mph");
        put(0x03, 0x57, "Speed/Distance Units", false, "km/h・km", "mph・miles");
        put(0x03, 0x58, "Auto Interior Illumination", false, "Max", "High", "Mid", "Low", "Min", "Off");
        put(0x03, 0x5C, "Tachometer", false, "On", "Off");
        put(0x03, 0x5F, "Change Display Language 5", false, "English", "Deutsch", "Italiano", "Français", "Español", "Português", "Nederlands", "Dansk", "Svenska", "Norsk", "Suomi", "русский", "Polski");

        // Cat 0x04
        put(0x04, 0x01, "Memory Position Link", false, "On", "Off");
        put(0x04, 0x02, "Steering Wheel Movement at Entry/Exit", false, "On", "Off");
        put(0x04, 0x03, "Default", true, "Yes", "No");
        put(0x04, 0x04, "Seat Position Movement At Entry/Exit", false, "On", "Off");
        put(0x04, 0x05, "Easy Entry/Exit", false, "Seat & Steering Wheel", "Seat Only", "Steering Wheel Only", "Off");
        put(0x04, 0x06, "Auto Seat Belt Tension", false, "On", "Off");

        // Cat 0x05
        put(0x05, 0x01, "Customize Card Key Interlock", false, "On", "Off");
        put(0x05, 0x02, "Customize Interlock", false, "On", "Off");
        put(0x05, 0x03, "Smart Functions", false, "On", "Off");
        put(0x05, 0x04, "Remote Start System On/Off", false, "On", "Off");
        put(0x05, 0x0B, "PTG Keyless Lock Answer Back Buzzer", false, "On", "Off");
        put(0x05, 0x0C, "PTL Keyless Lock Answer Back Buzzer", false, "On", "Off");
        put(0x05, 0x0D, "PTG Keyless Lock Answer Back Hazard", false, "On", "Off");
        put(0x05, 0x0E, "PTL Keyless Lock Answer Back Hazard", false, "On", "Off");
        put(0x05, 0x0F, "PTG Keyless Lock Answer Back Buzzer Sound", false, "Standard", "Small");
        put(0x05, 0x10, "PTL Keyless Lock Answer Back Buzzer Sound", false, "Standard", "Small");
        put(0x05, 0x13, "Default", true, "Yes", "No");
        put(0x05, 0x14, "Remote Start System On/Off", false, "On", "Off");
        put(0x05, 0x15, "Door Unlock Mode", false, "Driver Door Only", "All Doors");
        put(0x05, 0x16, "Door Unlock Mode", false, "Driver Door Only", "All Doors");
        put(0x05, 0x17, "Keyless Access Beep Volume", false, "High", "Low");
        put(0x05, 0x18, "Keyless Access Beep Volume", false, "High", "Low");
        put(0x05, 0x19, "Keyless Access Light Flash", false, "On", "Off");
        put(0x05, 0x1A, "Keyless Access Light Flash", false, "On", "Off");
        put(0x05, 0x1B, "Keyless Access Beep", false, "On", "Off");
        put(0x05, 0x1C, "Keyless Access Beep", false, "On", "Off");

        // Cat 0x06
        put(0x06, 0x01, "CC&ASL/ACC&ASL Settings for Vehicle Speed Display Unit", false, "mph", "km/h");
        put(0x06, 0x03, "WELCOME LT Time", false, "TBD", "TBD");
        put(0x06, 0x04, "Interior Light Dimming Time", false, "15s", "30s", "60s");
        put(0x06, 0x05, "Headlight Auto Off Timer", false, "0s", "15s", "30s", "60s");
        put(0x06, 0x06, "Headlight Auto Off Timer", false, "0s", "15s", "30s", "60s");
        put(0x06, 0x07, "Auto Light Sensitivity", false, "Max", "High", "Mid", "Low", "Min");
        put(0x06, 0x08, "Auto Light Sensitivity", false, "Max", "High", "Mid", "Low", "Min");
        put(0x06, 0x09, "Auto Light Sensitivity", false, "Max", "High", "Mid", "Low", "Min");
        put(0x06, 0x0A, "Auto Interior Illumination Sensitivity", false, "Max", "High", "Mid", "Low", "Min");
        put(0x06, 0x0B, "Auto Light Sensitivity", false, "Max", "High", "Mid", "Low", "Min");
        put(0x06, 0x0C, "Auto Interior Illumination Sensitivity", false, "Max", "High", "Mid", "Low", "Min");
        put(0x06, 0x11, "Default", true, "Yes", "No");
        put(0x06, 0x12, "Accessory Light", false, "On", "Off");
        put(0x06, 0x13, "Auto Light Sensitivity", false, "Max", "High", "Mid", "Low", "Min");
        put(0x06, 0x14, "Auto Interior Illumination Sensitivity", false, "Max", "High", "Mid", "Low", "Min");
        put(0x06, 0x15, "Auto Headlight ON With Wiper ON", false, "On", "Off");
        put(0x06, 0x16, "Auto Headlight ON With Wiper ON", false, "On", "Off");

        // Cat 0x07
        put(0x07, 0x09, "Auto Lock Start-up Buzzer", false, "On", "Off");
        put(0x07, 0x0A, "Auto Lock Start-up Buzzer", false, "On", "Off");
        put(0x07, 0x0B, "Auto Lock Answer Back Buzzer", false, "On", "Off");
        put(0x07, 0x0C, "Auto Lock Answer Back Buzzer", false, "On", "Off");
        put(0x07, 0x0D, "Unlock Sensor Prohibited Time", false, "0s", "2s", "4s", "6s");
        put(0x07, 0x0E, "Unlock sensor Prohibited Time", false, "0s", "2s", "4s", "6s");
        put(0x07, 0x0F, "Auto Door Lock", false, "With Vehicle Speed", "Shift from P", "Off");
        put(0x07, 0x10, "Auto Door Lock", false, "With Vehicle Speed", "Off");
        put(0x07, 0x11, "Auto Door Lock", false, "With Vehicle Speed", "Off");
        put(0x07, 0x12, "Auto Door Unlock", false, "Shift To P", "IGN Off", "Off");
        put(0x07, 0x13, "Auto Door Unlock", false, "IGN Off", "Off");
        put(0x07, 0x14, "Auto Door Unlock", false, "IGN Off", "Off");
        put(0x07, 0x15, "Auto Door Unlock", false, "Driver Door with Shift to P", "All Doors with Shift to P", "Driver Door with IGN Off", "All Doors with IGN Off", "Off");
        put(0x07, 0x16, "Auto Door Unlock", false, "Driver Door with Shift to P", "All Doors with Shift to P", "Driver Door with IGN Off", "All Doors with IGN Off", "Off");
        put(0x07, 0x17, "Auto Door Unlock", false, "Driver Door with IGN Off", "All Doors with IGN Off", "Off");
        put(0x07, 0x18, "Auto Door Unlock", false, "Driver Door with IGN Off", "All Doors with IGN Off", "Off");
        put(0x07, 0x19, "Auto Door Unlock", false, "All Doors When Driver's Door Opens", "All Doors When Shifted to Park", "All Doors When Ignition Switched Off", "Off");
        put(0x07, 0x1A, "Auto Door Unlock", false, "All Doors When Driver's Door Opens", "All Doors When Shifted to Park", "All Doors When Ignition Switched Off", "Off");
        put(0x07, 0x1B, "Auto Door Unlock", false, "All Doors When Driver's Door Opens", "All Doors When Ignition Switched Off", "Off");
        put(0x07, 0x1C, "Auto Door Unlock", false, "All Doors When Driver's Door Opens", "All Doors When Ignition Switched Off", "Off");
        put(0x07, 0x1D, "Key and Remote Unlock Mode", false, "Driver Door", "All Doors");
        put(0x07, 0x1E, "Sunroof Key Off Timer Time", false, "45s", "0s");
        put(0x07, 0x1F, "Sunroof Key Off Timer Time", false, "45s", "0s");
        put(0x07, 0x20, "Power Windows (Sunroof) Key Cylinder Interlock", false, "On", "Off");
        put(0x07, 0x21, "Power Windows (Sunroof) Key Cylinder Interlock", false, "On", "Off");
        put(0x07, 0x22, "Power Windows (Sunroof) Keyless Interlock", false, "On", "Off");
        put(0x07, 0x23, "Power Windows (Sunroof) Keyless Interlock", false, "On", "Off");
        put(0x07, 0x2D, "Default", true, "Yes", "No");
        put(0x07, 0x2F, "Power Slide Door Keyless Open Mode", false, "Anytime", "When Unlocked");
        put(0x07, 0x30, "Walk Away Auto Lock", false, "On", "Off");
        put(0x07, 0x31, "Walk Away Auto Lock", false, "On", "Off");
        put(0x07, 0x32, "Keyless Lock Answer Back", false, "On", "Off");
        put(0x07, 0x33, "Security Relock Timer", false, "90s", "60s", "30s");
        put(0x07, 0x34, "Security Alarm", false, "On", "Off");
        put(0x07, 0x35, "Security Alarm", false, "On", "Off");
        put(0x07, 0x36, "Walk Away Auto Lock", false, "On", "Off");
        put(0x07, 0x37, "Auto Folding Door Mirror", false, "Auto Fold With Keyless", "Manual Only");

        // Cat 0x08
        put(0x08, 0x03, "Front Wiper Action", false, "Intermittent", "Speed Sensitive");
        put(0x08, 0x04, "Front Wiper Action", false, "Intermittent", "Speed Sensitive");
        put(0x08, 0x05, "Front Wiper Action", false, "Intermittent", "Speed Sensitive");
        put(0x08, 0x06, "Front Wiper Action", false, "Intermittent", "Speed Sensitive");
        put(0x08, 0x07, "Wiper Action", false, "Rain Sensing", "Intermittent", "Speed Sensitive");
        put(0x08, 0x08, "Wiper Action", false, "Rain Sensing", "Intermittent", "Speed Sensitive");
        put(0x08, 0x09, "Wiper Action", false, "Rain Sensing", "Intermittent", "Speed Sensitive");
        put(0x08, 0x0A, "Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x0B, "Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x0C, "Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x0D, "Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x0E, "Wiper Action on Vehicle Startup", false, "On", "Off");
        put(0x08, 0x0F, "Wiper Action on Vehicle Startup", false, "On", "Off");
        put(0x08, 0x10, "Wiper Action on Vehicle Startup", false, "On", "Off");
        put(0x08, 0x11, "Wiper Action on Vehicle Startup", false, "On", "Speed Sensitive");
        put(0x08, 0x12, "Rear Wiper Action", false, "Intermittent", "Continuous");
        put(0x08, 0x13, "Rear Wiper Action", false, "Intermittent", "Continuous");
        put(0x08, 0x14, "Rear Wiper Action", false, "Intermittent", "Continuous");
        put(0x08, 0x15, "Rear Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x16, "Rear Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x17, "Rear Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x18, "Rear Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x19, "Rear Wiper Reverse Interlock", false, "On", "Off");
        put(0x08, 0x1A, "Rear Wiper Reverse Interlock", false, "On", "Off");
        put(0x08, 0x1B, "Rear Wiper Reverse Interlock", false, "On", "Off");
        put(0x08, 0x1C, "Rear Wiper Reverse Interlock", false, "On", "Off");
        put(0x08, 0x1D, "Rear Wiper Action on Vehicle Startup", false, "On", "Off");
        put(0x08, 0x1E, "Rear Wiper Action", false, "Intermittent", "Continuous");
        put(0x08, 0x1F, "Rear Wiper Washer Interlock", false, "On", "Off");
        put(0x08, 0x20, "Rear Wiper Reverse Interlock", false, "On", "Off");
        put(0x08, 0x21, "Default", true, "Yes", "No");
        put(0x08, 0x22, "Auto Headlight On with Wiper On", false, "On", "Off");

        // Cat 0x0A
        put(0x0A, 0x01, "ECU Setting 0x0A:0x01", false, "Off", "On");
        put(0x0A, 0x02, "Keyless Open Mode", false, "Anytime", "When Unlocked");
        put(0x0A, 0x03, "Power Open By Outer Handle", false, "Off (Manual only)", "On (Power/Manual)");

        // Cat 0x0B
        put(0x0B, 0x01, "Preferred IDS Mode", false, "Last Used", "Comfort", "Normal", "Sport");

    }

    public static Entry get(int cat, int id) {
        return CATALOG.get(key(cat, id));
    }

    public static boolean isProtected(int cat, int id) {
        Entry e = CATALOG.get(key(cat, id));
        return e != null && e.protectedAction;
    }

    public static boolean hasVerifiedOptions(int cat, int id) {
        Entry e = CATALOG.get(key(cat, id));
        return e != null && e.options != null && e.options.length > 0 && e.options[0].length() > 0;
    }

    public static int optionCount(int cat, int id) {
        Entry e = CATALOG.get(key(cat, id));
        return (e != null && e.options != null) ? e.options.length : 0;
    }

    public static String itemName(int cat, int id) {
        Entry e = CATALOG.get(key(cat, id));
        if (e != null && e.title != null && e.title.length() > 0) {
            return e.title;
        }
        return String.format("Unmapped ECU Setting [0x%02X:0x%02X]", cat, id);
    }

    /**
     * Returns Honda's exact US-English option label for 1-based ECU value val (1..N),
     * or null if unmapped/out-of-range.
     */
    public static String optionLabel(int cat, int id, int val) {
        Entry e = CATALOG.get(key(cat, id));
        if (e != null && e.options != null && val >= 1 && val <= e.options.length) {
            String lbl = e.options[val - 1];
            if (lbl != null && lbl.length() > 0) return lbl;
        }
        return null;
    }
}
