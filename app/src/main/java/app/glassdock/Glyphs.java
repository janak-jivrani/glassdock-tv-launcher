package app.glassdock;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

import java.util.HashMap;
import java.util.Map;

/**
 * The small icons of menus and search, found by the English name of the entry. An entry with a colour gets a tile with a
 * white symbol, as in the system settings of a desktop; one without gets only the symbol, as in its menus.
 *
 * <p>Symbols are drawn on a 24 x 24 grid. Lines and filled parts are two texts of simple commands: M, L, C and Z as in
 * SVG; O x y r a circle; R l t r b radius a box; E l t r b an oval; A x y r from sweep an arc; T x y r1 r2 n rays;
 * G x y r1 r2 n a cogwheel. X x y r cuts a circle out of what came before; W n at the start sets the line width.
 */
final class Glyphs {
    private static final int BLUE = 0xFF0088FF, GRAY = 0xFF8E8E93, GREEN = 0xFF34C759, RED = 0xFFFF383C,
            ORANGE = 0xFFFF9F0A, INDIGO = 0xFF5E5CE6, CYAN = 0xFF0FC0E8, PINK = 0xFFFF2D55, INK = 0xFF101012;
    /** Name to {line commands, fill commands}. */
    static final Map<String, String[]> SHAPES = new HashMap<>();
    static final Map<String, Integer> COLOURS = new HashMap<>();
    private static final Map<String, Path[]> PATHS = new HashMap<>();
    private static final Map<Integer, Shader> SHADERS = new HashMap<>();   // menus redraw often; make each only once
    private static final Map<String, Bitmap> TILES = new HashMap<>();
    private static final Map<Integer, Shader> INKS = new HashMap<>();
    private static Path plate;
    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static void add(int colour, String lines, String fill, String... names) {
        for (String name : names) {
            SHAPES.put(name, new String[]{lines, fill});
            if (colour != 0) COLOURS.put(name, colour);
        }
    }

    static {
        String globe = "O 12 12 8 E 8.4 4 15.6 20 M 4 12 L 20 12", clock = "O 12 12 8 M 12 7.4 L 12 12 L 15 13.8",
                sun = "T 12 12 6.4 8.8 8", tv = "R 3.5 5 20.5 16.5 2.2 M 8.5 19.8 L 15.5 19.8",
                photo = "R 3.5 5.5 20.5 18.5 2.6 M 4.4 16.4 L 9.4 11.4 L 13 15 L 15.4 12.9 L 19.6 16.4",
                moon = "M 19 14.6 C 12.6 16.4 7.6 11 9.8 4.8 C 5.8 6.2 3.8 10.4 5 14.4 C 7 20.4 15.4 21 19 14.6 Z",
                sand = "M 7 4.5 L 17 4.5 M 7 19.5 L 17 19.5 M 8.2 4.5 C 8.2 9.6 11 10.6 11 12 C 11 13.4 8.2 14.4 8.2 19.5 "
                        + "M 15.8 4.5 C 15.8 9.6 13 10.6 13 12 C 13 13.4 15.8 14.4 15.8 19.5",
                trash = "M 5 7 L 19 7 M 9.4 7 L 9.4 4.4 L 14.6 4.4 L 14.6 7 M 6.8 7 L 7.8 19.6 L 16.2 19.6 L 17.2 7 "
                        + "M 10.4 10.6 L 10.4 16 M 13.6 10.6 L 13.6 16";
        // Settings
        add(GRAY, tv, "", "TV settings", "The TV's own");
        add(BLUE, "W 2.7 A 12 18.6 7 227 86 A 12 18.6 12 227 86", "M 12 19.6 L 9.5 16.8 C 10.8 15.5 13.2 15.5 14.5 16.8 Z", "Wi-Fi", "Network");
        add(GRAY, "W 1.7 M 12 12 L 18.4 12 M 12 12 L 8.8 6.5 M 12 12 L 8.8 17.5", "G 12 12 8.8 10.2 24 X 12 12 6.5 O 12 12 2",
                "System", "Settings", "General");
        add(INK, "O 12 12 8", "A 12 12 8 90 180 Z X 12 12 3.4 A 12 12 3.4 -90 180 Z", "Appearance", "Auto", "Light or dark");
        add(CYAN, "W 1.4 O 16.70 12.00 3.1 O 15.32 15.32 3.1 O 12.00 16.70 3.1 O 8.68 15.32 3.1 O 7.30 12.00 3.1 O 8.68 8.68 3.1 O 12.00 7.30 3.1 O 15.32 8.68 3.1", "", "Wallpaper");
        add(CYAN, photo, "O 15.4 9.2 1.5", "My wallpaper", "My picture");
        add(INDIGO, "", "R 4.6 4.6 11 11 2 R 13 4.6 19.4 11 2 R 4.6 13 11 19.4 2 R 13 13 19.4 19.4 2", "Widgets");
        add(RED, "O 12 12 8 M 9.2 9.2 L 14.8 14.8 M 14.8 9.2 L 9.2 14.8", "", "Close apps", "Close all");
        add(INDIGO, "", moon, "Sleep timer", "Dark", "Focus", "Focus on or off");
        add(ORANGE, "T 12 12 6.4 8.8 8", "O 12 12 4.2 X 14.2 10.4 3.4", "Night Shift", "Warmth", "Night Shift on or off");
        add(ORANGE, clock, "", "For 1 hour", "Schedule", "Every day", "From", "To");
        add(INDIGO, "O 12 12 8", "O 12 12 3.6", "Until I turn it off");
        add(ORANGE, "M 4 18.4 L 20 18.4 M 12 4.4 L 12 7 M 4.8 9 L 6.6 10.6 M 19.2 9 L 17.4 10.6", "A 12 18.4 5 180 180 Z", "Until tomorrow");
        add(0xFF30B0C7, tv + " M 12 7.8 L 12 11 L 14.2 12.2", "", "Screen saver");
        add(BLUE, "R 4.4 4.4 19.6 19.6 4.6", "R 8 8 16 16 2.4", "Icon style", "Default", "Clear", "Tinted");
        add(INDIGO, "", "R 4 4 11 11 2.2 R 13 4 20 11 2.2 R 4 13 11 20 2.2 M 16 13.6 L 17 13.6 L 17 16 L 19.4 16 L 19.4 17 L 17 17 L 17 19.4 "
                + "L 16 19.4 L 16 17 L 13.6 17 L 13.6 16 L 16 16 Z", "Widget gallery");
        add(0, "R 3 7.4 21 16.8 3.4", "O 7.8 12.1 1.6 O 12 12.1 1.6 O 16.2 12.1 1.6", "GlassDock");
        add(INDIGO, "", moon, "Sleep");
        add(GRAY, "O 10.6 10.6 5.8 M 15 15 L 19.4 19.4", "", "Search", "Spotlight");
        add(BLUE, "M 5.4 8.4 L 18.6 8.4 L 17.6 19.6 L 6.4 19.6 Z M 8.8 8.4 C 8.8 3.4 15.2 3.4 15.2 8.4", "", "Play Store");
        add(BLUE, "M 3.8 8.4 L 20.2 8.4 L 20.2 12.8 L 17 16.2 L 7 16.2 L 3.8 12.8 Z M 8.2 12 L 15.8 12", "", "Inputs");
        add(BLUE, globe, "", "Language", "World clocks", "Clock of any city", "Africa", "America", "Asia", "Atlantic",
                "Australia", "Europe", "Indian", "Pacific");
        // System
        add(BLUE, "", "O 6.4 6.4 1.9 O 12 6.4 1.9 O 17.6 6.4 1.9 O 6.4 12 1.9 O 12 12 1.9 O 17.6 12 1.9 "
                + "O 6.4 17.6 1.9 O 12 17.6 1.9 O 17.6 17.6 1.9", "All apps", "Apps");
        add(BLUE, sun, "O 12 12 3.9", "Picture", "Displays");
        add(ORANGE, sun, "O 12 12 3.9", "Light");
        add(PINK, "W 1.7 A 10 12 3.6 -40 80 A 10 12 7 -40 80 A 10 12 10.4 -40 80",
                "M 2.8 9.6 L 5.8 9.6 L 10.2 5.8 L 10.2 18.2 L 5.8 14.4 L 2.8 14.4 Z", "Sound");
        add(BLUE, "M 7.4 8 L 16.2 16 L 12 20 L 12 4 L 16.2 8 L 7.4 16", "", "Bluetooth", "Devices");
        add(BLUE, "", "O 12 8.4 3.6 M 5 19.2 C 5 11.4 19 11.4 19 19.2 Z", "Accounts");
        add(GRAY, "R 3.5 7.6 20.5 16.4 2.4 M 7 12 L 12.6 12", "O 16.8 12 1.2", "Storage and reset");
        add(GRAY, "R 3 6.4 21 17.6 2.4 M 8.4 14.2 L 15.6 14.2",
                "O 7 10.2 1 O 10.3 10.2 1 O 13.7 10.2 1 O 17 10.2 1", "Keyboard", "Remote & Keyboard");
        add(BLUE, clock, "", "Date and time");
        add(BLUE, "O 12 12 8.6 M 8 10.4 L 16 10.4 M 12 10.4 L 12 13.4 L 9.8 17 M 12 13.4 L 14.2 17", "O 12 7.6 1.4",
                "Accessibility", "Accessibility settings", "GlassDock helper");
        add(BLUE, "M 8.8 11 L 8.8 8.4 C 8.8 4.2 15.2 4.2 15.2 8.4 L 15.2 11", "R 6.4 10.8 17.6 19.2 2.2", "Security", "Privacy & Security");
        add(GREEN, "O 12 12 8 M 12 8 L 12 15.8 M 8.9 12.8 L 12 15.9 L 15.1 12.8", "", "System update");
        add(GRAY, "O 12 12 8 M 12 11.4 L 12 16.4", "O 12 8 1.3", "About this TV", "Device details");
        // Screen saver, wallpaper and widgets
        add(INK, clock, "", "GlassDock clock");
        add(INK, "M 3 12 L 21 12", "R 3 6 11.3 11 1.6 R 12.7 6 21 11 1.6 R 3 13 11.3 18 1.6 R 12.7 13 21 18 1.6", "Flip clock");
        add(0xFFAF52DE, "O 9 9.4 4.6 O 15 9.4 4.6 O 12 14.8 4.6", "", "Moving colours");
        add(ORANGE, photo, "O 15.4 9.2 1.5", "Photos", "Media");
        add(CYAN, "R 3.4 8 17 19 2.2 M 7.4 5 L 18.4 5 C 19.8 5 20.6 5.8 20.6 7.2 L 20.6 15.6", "M 8.4 10.6 L 13.2 13.5 L 8.4 16.4 Z",
                "Slideshow", "Wallpapers folder", "Pictures from");
        add(BLUE, clock, "", "Change picture");
        add(GREEN, "", "M 8.6 5.8 L 18.6 12 L 8.6 18.2 Z", "Start now");
        add(GREEN, photo, "O 15.4 9.2 1.5", "Pictures on this TV");
        add(BLUE, tv, "R 6.4 7.8 11 13.6 1 R 13 7.8 17.6 13.6 1", "On screen", "Show on this desktop");
        add(GREEN, "O 12 12 8 M 12 8 L 12 16 M 8 12 L 16 12", "", "Make your own");
        add(ORANGE, clock, "", "Time", "Clock style", "Analog");
        add(ORANGE, "R 3 6.2 21 17.8 3.2 M 7.6 9.8 L 7.6 14.2 M 16.4 9.8 L 16.4 14.2", "O 12 10.4 1.1 O 12 13.6 1.1", "Digital");
        add(ORANGE, "O 9.2 9.2 5.8 M 9.2 6.2 L 9.2 9.2 L 11 10.2", "R 12.6 15.8 21 20.6 1.8", "Both");
        add(RED, "R 4 5.6 20 19.6 2.4 M 4 10 L 20 10 M 8 3.8 L 8 7 M 16 3.8 L 16 7", "", "Calendar");
        add(GREEN, "A 12 12 7.4 -90 250", "O 12 12 2", "Progress");
        add(PINK, sand, "", "Countdowns", "Countdown");
        add(BLUE, "", "R 4.6 14 8.2 19 1 R 10.2 9.6 13.8 19 1 R 15.8 5 19.4 19 1", "TV and network");
        add(0xFFAF52DE, "", "M 12 3.6 L 14.5 9 L 20.3 9.7 L 16 13.7 L 17.1 19.5 L 12 16.6 L 6.9 19.5 L 8 13.7 L 3.7 9.7 "
                + "L 9.5 9 Z", "Fun");
        add(GRAY, "M 8.6 4.8 L 5 8.4 L 8.6 12 M 5.2 8.4 L 13.6 8.4 C 20.8 8.4 20.8 18.6 13.6 18.6 L 9 18.6", "",
                "Back to the first three");
        add(0xFFF5B800, "R 5.4 4 18.6 20 2.2 M 8.6 8.8 L 15.4 8.8 M 8.6 12.2 L 15.4 12.2 M 8.6 15.6 L 12.4 15.6", "",
                "Note", "New note", "Quick Note");
        add(ORANGE, "M 7.2 9.6 L 16.8 9.6 M 7.2 14.4 L 16.8 14.4", "", "Calculator");
        // Inputs
        add(BLUE, "M 3.8 8.4 L 20.2 8.4 L 20.2 12.8 L 17 16.2 L 7 16.2 L 3.8 12.8 Z M 8.2 12 L 15.8 12", "", "Input");
        add(GREEN, "R 3.5 8 20.5 19.4 2.4 M 8 3.8 L 12 8 L 16 3.8", "", "Live TV");
        // Menus of one app or widget
        add(0, "M 13.4 4.8 L 19.2 4.8 L 19.2 10.6 M 19 5 L 11.4 12.6 M 10 6.6 L 7.4 6.6 C 5.4 6.6 4.8 7.2 4.8 9.2 "
                + "L 4.8 16.6 C 4.8 18.6 5.4 19.2 7.4 19.2 L 14.8 19.2 C 16.8 19.2 17.4 18.6 17.4 16.6 L 17.4 14", "",
                "Open");
        add(0, "M 19 12 L 5 12 M 10.6 6.4 L 5 12 L 10.6 17.6", "", "Move left");
        add(0, "M 5 12 L 19 12 M 13.4 6.4 L 19 12 L 13.4 17.6", "", "Move right");
        add(0, "O 12 12 8 M 8.2 12 L 15.8 12", "", "Remove from Dock");
        add(0, "O 12 12 8 M 12 8.2 L 12 15.8 M 8.2 12 L 15.8 12", "", "Add to Dock");
        add(0, "O 12 12 8 M 12 11.4 L 12 16.4", "O 12 8 1.2", "App info");
        add(0, "M 5.4 8.4 L 18.6 8.4 L 17.6 19.6 L 6.4 19.6 Z M 8.8 8.4 C 8.8 3.4 15.2 3.4 15.2 8.4", "",
                "Show in Play Store");
        add(0, trash, "", "Uninstall", "Remove");
        add(0, "M 12 19 L 12 5 M 6.4 10.6 L 12 5 L 17.6 10.6", "", "Move up");
        add(0, "M 12 5 L 12 19 M 6.4 13.4 L 12 19 L 17.6 13.4", "", "Move down");
        String folder = "M 3.8 17.4 L 3.8 7 C 3.8 5.8 4.4 5.2 5.6 5.2 L 9.4 5.2 L 11.4 7.4 L 18.4 7.4 C 19.6 7.4 20.2 8 20.2 9.2 "
                + "L 20.2 17.4 C 20.2 18.6 19.6 19.2 18.4 19.2 L 5.6 19.2 C 4.4 19.2 3.8 18.6 3.8 17.4 Z";
        add(0, folder, "", "Move to folder", "Ungroup");
        add(CYAN, folder, "", "Folder", "Folders in the Dock");
        add(0, folder + " M 12 10.4 L 12 16 M 9.2 13.2 L 14.8 13.2", "", "New folder");
        add(0, folder + " M 9.2 13.2 L 14.8 13.2", "", "Take out of folder");
        add(0, "M 5 19 L 6 15 L 16 5 L 19 8 L 9 18 Z M 13.6 7.4 L 16.6 10.4", "", "Rename");
        String bolt = "M 8.8 11 L 8.8 8.4 C 8.8 4.2 15.2 4.2 15.2 8.4 L 15.2 11", body = "R 6.4 10.8 17.6 19.2 2.2";
        add(0, bolt, body, "Lock with PIN", "Unlock for everyone");
        add(GRAY, bolt, body, "App lock", "Set a PIN", "Change PIN");
        add(RED, "M 8.8 11 L 8.8 7.4 C 8.8 3.2 15.2 3.2 15.2 7.4", body, "Turn off app lock");
        // Control Center, notifications and what is playing
        add(GRAY, "W 1.7 R 4 4.4 20 10.8 3.2", "R 5.6 6 11.6 9.2 1.6 R 3.2 12.9 20.8 20.5 3.8 X 16.8 16.7 2.3", "Control Center", "Menu Bar");
        String bell = "M 5.4 16.6 C 7.6 14.4 6.6 12 7.2 9.4 C 8.4 4.2 15.6 4.2 16.8 9.4 C 17.4 12 16.4 14.4 18.6 16.6 Z";
        add(RED, "", "M 5 17.4 C 7.4 15 6.2 12.4 6.9 9.4 C 8.3 3.8 15.7 3.8 17.1 9.4 C 17.8 12.4 16.6 15 19 17.4 Z X 16.6 6.4 4.3 "
                + "O 16.6 6.4 3 M 9.8 18.8 L 14.2 18.8 C 13.6 21.2 10.4 21.2 9.8 18.8 Z", "Notifications", "Show notifications", "Allow notifications",
                "Banners");
        add(GRAY, bell + " M 5 5 L 19 19", "", "Take permission back");
        add(RED, "", "R 4 6.8 17.2 20 3.6 X 17.2 6.8 4.6 O 17.2 6.8 3.2", "Badges");
        add(BLUE, "R 3.4 8 9.4 16 1.8 R 14.6 8 20.6 16 1.8", "R 8.6 6 15.4 18 2", "Recent apps");
        add(PINK, "M 9 17 L 9 6.4 L 18.4 4.6 L 18.4 15", "O 7 17 2.4 O 16.4 15 2.4", "Now Playing", "Interface sounds");
        add(0, "", "R 7 5.6 10.4 18.4 1 R 13.6 5.6 17 18.4 1", "Pause");
        add(0, "", "M 4.6 6 L 12.4 12 L 4.6 18 Z M 12 6 L 19.8 12 L 12 18 Z", "Next track", "Play or pause");
        add(0, "", "M 19.4 6 L 11.6 12 L 19.4 18 Z M 12 6 L 4.2 12 L 12 18 Z", "Previous");
        // Desktops, stacks, shortcuts, Screen Time, Kids mode, backup and weather
        String monitor = "R 3.5 4.6 20.5 16 2.2 M 9 19.6 L 15 19.6", cloud = "M 7.4 18 C 2.6 18 2.8 11.4 7.2 11.6 C 7.6 5.6 16 5.2 16.8 11 "
                + "C 21.6 10.8 21.6 18 17 18 Z", hourglass = sand, button = "O 12 12 6.4";
        add(BLUE, monitor, "R 6 7 9.6 13.6 0.8 R 10.8 7 18 13.6 0.8", "Desktops", "Next desktop");
        add(GREEN, monitor + " M 12 7.4 L 12 13.2 M 9.1 10.3 L 14.9 10.3", "", "Add a desktop");
        add(INDIGO, "M 7 6 L 17 6 M 8.6 3.4 L 15.4 3.4", "R 4.6 8.6 19.4 20.4 3", "Widget stack", "Stack with", "Turn stacks");
        add(0, "", "R 3 7 8.4 17 1.4 R 9.4 7 14.8 17 1.4 R 15.8 7 21 17 1.4", "Lay side by side");
        add(CYAN, "", cloud, "Weather", "City");
        add(CYAN, "R 9.6 3.6 14.4 15.4 2.4", "O 12 17 3.6 R 11.2 8 12.8 16 0.6", "Unit");
        add(PINK, "", "M 12 3.4 L 20.4 7.8 L 12 12.2 L 3.6 7.8 Z M 3.6 11.6 L 6.4 10.2 L 12 13.2 L 17.6 10.2 L 20.4 11.6 L 12 16 Z "
                + "M 3.6 15.6 L 6.4 14.2 L 12 17.2 L 17.6 14.2 L 20.4 15.6 L 12 20 Z", "Shortcuts", "Shortcut");
        add(GREEN, "O 12 12 8 M 12 8 L 12 16 M 8 12 L 16 12", "", "New shortcut", "Add a step", "Start empty");
        add(INDIGO, "", moon, "Movie night", "Good night");
        add(ORANGE, sun, "O 12 12 3.9", "Good morning");
        add(GRAY, "R 8 3 16 21 3.4 M 10.8 17 L 13.2 17", "O 12 8.4 2.2", "Remote shortcuts", "Home twice", "Hold Home", "Hold Back", "Play button");
        add(GRAY, "O 12 12 8 M 6.4 6.4 L 17.6 17.6", "", "Nothing");
        add(RED, "", button, "Red button", "Hold red");
        add(GREEN, "", button, "Green button", "Hold green");
        add(0xFFF5B800, "", button, "Yellow button", "Hold yellow");
        add(BLUE, "", button, "Blue button", "Hold blue");
        add(INDIGO, hourglass, "", "Screen Time", "Show Screen Time", "Turn on Screen Time");
        add(GRAY, hourglass, "", "Turn off Screen Time");
        add(RED, trash, "", "Delete the history", "Delete");
        add(BLUE, "R 5 3.4 13.4 20.6 2.2 M 8.4 17.6 L 10 17.6 M 16 8.6 C 17.6 10.6 17.6 13.4 16 15.4 M 18.4 6.4 C 21.2 9.8 21.2 14.2 18.4 17.6", "", "Send from phone");
        add(PINK, "M 15.4 9.6 L 20.2 14.4 M 20.2 9.6 L 15.4 14.4", "M 2.8 9.6 L 5.8 9.6 L 10.2 5.8 L 10.2 18.2 L 5.8 14.4 L 2.8 14.4 Z", "Mute");
        add(0xFF34C759, "O 12 12 8 A 12 12.6 4.2 20 140", "O 9.2 10 1.2 O 14.8 10 1.2", "Kids mode", "Turn on Kids mode");
        add(GRAY, "O 12 12 8 A 12 12.6 4.2 20 140", "O 9.2 10 1.2 O 14.8 10 1.2", "Turn off Kids mode");
        add(BLUE, "R 4 4 20 20 4.4 M 8 12.4 L 11 15.4 L 16.2 9", "", "Allowed apps");
        add(ORANGE, clock, "", "Daily limit", "15 more minutes", "1 more hour");
        add(GREEN, "M 12 4 L 12 14 M 8.2 10.4 L 12 14.2 L 15.8 10.4 M 4.4 15 L 4.4 19.4 L 19.6 19.4 L 19.6 15", "", "Save a backup", "Backup");
        add(BLUE, "A 12 12.4 7.4 -60 300 M 12 8.4 L 12 12.6 L 15 14.2 M 8.4 3.6 L 8.6 6.6 L 5.6 7", "", "Restore a backup", "Restore",
                "Restore from a file");
        // Mission Control, Focus modes, Finder, the Lock Screen and making things easier to see
        add(INK, "", "R 3 4.4 13.4 11.4 1.6 R 15 4.4 21 11.4 1.6 R 3 13 9 19.6 1.6 R 10.6 13 21 19.6 1.6", "Mission Control");
        add(BLUE, "", "M 3 17.8 L 3 6.6 C 3 5.4 3.8 4.6 5 4.6 L 9.2 4.6 L 11.4 7 L 19 7 C 20.2 7 21 7.8 21 9 L 21 17.8 C 21 19 20.2 19.6 19 19.6 "
                + "L 5 19.6 C 3.8 19.6 3 19 3 17.8 Z", "Finder");
        add(INDIGO, "", moon, "Do Not Disturb");
        add(0xFFAF52DE, "R 3.4 5.4 20.6 18.6 2.4 M 7.6 5.6 L 7.6 18.4 M 16.4 5.6 L 16.4 18.4 M 3.6 12 L 20.4 12", "", "Movie");
        add(0xFFAF52DE, "", "O 12 8.4 3.6 M 5 19.2 C 5 11.4 19 11.4 19 19.2 Z", "Personal");
        add(0xFF30B0C7, "R 3.6 8 20.4 19 2.2 M 9 7.8 L 9 5.2 L 15 5.2 L 15 7.8 M 3.8 13 L 20.2 13", "", "Work");
        add(BLUE, "M 7.4 8 L 16.6 8 C 20.4 8 21.6 17.6 18.8 17.6 C 17 17.6 16 14.8 14.4 14.8 L 9.6 14.8 C 8 14.8 7 17.6 5.2 17.6 C 2.4 17.6 3.6 8 7.4 8 Z "
                + "M 8.8 9.8 L 8.8 12.6 M 7.4 11.2 L 10.2 11.2", "O 15.4 11.2 1.1", "Gaming");
        add(ORANGE, "M 12 7 C 9.6 5.2 6.4 5 3.8 5.8 L 3.8 18 C 6.4 17.2 9.6 17.4 12 19.2 C 14.4 17.4 17.6 17.2 20.2 18 L 20.2 5.8 C 17.6 5 14.4 5.2 12 7 Z M 12 7 L 12 19",
                "", "Reading");
        add(PINK, "M 9 17 L 9 6.4 L 18.4 4.6 L 18.4 15", "O 7 17 2.4 O 16.4 15 2.4", "Music");
        add(GREEN, "", "M 12 3.6 L 14.5 9 L 20.3 9.7 L 16 13.7 L 17.1 19.5 L 12 16.6 L 6.9 19.5 L 8 13.7 L 3.7 9.7 L 9.5 9 Z", "Custom");
        add(GREEN, "O 12 12 8 M 12 8 L 12 16 M 8 12 L 16 12", "", "Add Focus\u2026");
        add(RED, "", "R 4 6.8 17.2 20 3.6 X 17.2 6.8 4.6 O 17.2 6.8 3.2", "Allowed notifications");
        add(BLUE, monitor, "R 6 7 9.6 13.6 0.8 R 10.8 7 18 13.6 0.8", "Desktop");
        add(0, clock, "", "Recents");
        add(CYAN, photo, "O 15.4 9.2 1.5", "Pictures");
        add(0xFFAF52DE, "R 3.4 6 15.4 18 2.4", "M 16.6 10.6 L 20.6 7.8 L 20.6 16.2 L 16.6 13.4 Z", "Videos", "Use the videos folder", "Choose a video in Finder");
        add(0, "M 3 12 C 6.4 5.6 17.6 5.6 21 12 C 17.6 18.4 6.4 18.4 3 12 Z O 12 12 3", "", "Quick Look");
        add(0, photo, "O 15.4 9.2 1.5", "Set as wallpaper");
        add(0, tv + " M 12 7.8 L 12 11 L 14.2 12.2", "", "Use as screen saver");
        add(0, "M 13.4 4.8 L 19.2 4.8 L 19.2 10.6 M 19 5 L 11.4 12.6 M 10 6.6 L 7.4 6.6 C 5.4 6.6 4.8 7.2 4.8 9.2 L 4.8 16.6 C 4.8 18.6 5.4 19.2 7.4 19.2 "
                + "L 14.8 19.2 C 16.8 19.2 17.4 18.6 17.4 16.6 L 17.4 14", "", "Open in another app");
        add(INK, bolt, body, "Lock Screen");
        add(0, bolt, body, "Lock now", "Ask for the PIN");
        add(GRAY, "R 3.6 5 20.4 16.4 3 M 8 9 L 16 9 M 8 12.6 L 13 12.6 M 8 16.6 L 8 20 L 12 16.6", "", "Message");
        add(GRAY, "R 4 4.4 11 11 2.2 R 13 4.4 20 11 2.2 R 4 13 11 19.6 2.2 M 16.5 13.4 L 16.5 19.4 M 13.5 16.4 L 19.5 16.4", "", "Edit controls", "Add a control", "Notification Center widgets", "Edit widgets");
        // Dock and looks
        add(INK, "W 1.7 R 3.5 5 20.5 19 2.8 M 3.6 8.4 L 20.4 8.4", "R 6.4 14 17.6 16.8 0.8", "Dock", "Desktop & Dock", "Dock position on screen", "Magnification");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 6.4 14 17.6 17 1.2", "Position", "Bottom");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 6.4 7 17.6 10 1.2", "Top");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 9 9.4 15 14.6 1.2", "Centre", "Placement", "Widget size");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 5.8 7.2 11 11.6 1.2", "Top left");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 13 7.2 18.2 11.6 1.2", "Top right");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 5.8 12.4 11 16.8 1.2", "Bottom left");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 13 12.4 18.2 16.8 1.2", "Bottom right");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 5.6 7.4 8.6 16.6 1.2", "Left");
        add(INK, "R 3.5 5 20.5 19 2.4", "R 15.4 7.4 18.4 16.6 1.2", "Right");
        add(BLUE, "M 5 12 L 19 12 M 8.4 8.4 L 4.8 12 L 8.4 15.6 M 15.6 8.4 L 19.2 12 L 15.6 15.6", "", "Size");
        add(BLUE, "", "R 9.6 9.6 14.4 14.4 1.4", "Small", "Less");
        add(BLUE, "", "R 7.8 7.8 16.2 16.2 2.2", "Medium");
        add(BLUE, "", "R 5.6 5.6 18.4 18.4 3.2", "Large", "More");
        add(INDIGO, "O 10.6 10.6 5.8 M 15 15 L 19.4 19.4 M 10.6 8.2 L 10.6 13 M 8.2 10.6 L 13 10.6", "", "Magnification");
        add(GRAY, "R 3.5 5 20.5 19 2.4 M 12 9 L 12 15.4 M 9 12.6 L 12 15.6 L 15 12.6", "", "Hide automatically");
        add(GRAY, "R 3.6 7.4 20.4 16.6 4.6", "O 8.2 12 2.8", "Off");
        add(GREEN, "R 3.6 7.4 20.4 16.6 4.6", "O 15.8 12 2.8", "On");
        add(PINK, "O 12 12 8", "O 9 9.4 1.6 O 15 9.4 1.6 O 9 15 1.6 O 15 15 1.6", "Accent colour");
    }

    private Glyphs() {
    }

    static boolean has(String name) {
        return SHAPES.containsKey(name);
    }

    /** The numbers a command takes, or -1 for an unknown one. */
    static int count(String command) {
        int at = "MLCZOREATGXW".indexOf(command);
        return at < 0 || command.length() != 1 ? -1 : new int[]{2, 2, 6, 0, 3, 5, 4, 5, 5, 5, 3, 1}[at];
    }

    private static Path path(String text) {
        Path p = new Path();
        String[] t = text.isEmpty() ? new String[0] : text.split(" ");
        for (int i = 0; i < t.length; ) {
            char c = t[i].charAt(0);
            float[] n = new float[count(t[i])];
            for (int k = 0; k < n.length; k++) n[k] = Float.parseFloat(t[i + 1 + k]);
            i += 1 + n.length;
            if (c == 'M') p.moveTo(n[0], n[1]);
            else if (c == 'L') p.lineTo(n[0], n[1]);
            else if (c == 'C') p.cubicTo(n[0], n[1], n[2], n[3], n[4], n[5]);
            else if (c == 'Z') p.close();
            else if (c == 'O') p.addCircle(n[0], n[1], n[2], Path.Direction.CW);
            else if (c == 'R') p.addRoundRect(n[0], n[1], n[2], n[3], n[4], n[4], Path.Direction.CW);
            else if (c == 'E') p.addOval(n[0], n[1], n[2], n[3], Path.Direction.CW);
            else if (c == 'A') p.arcTo(n[0] - n[2], n[1] - n[2], n[0] + n[2], n[1] + n[2], n[3], n[4], true);
            else if (c == 'X') {
                Path hole = new Path();
                hole.addCircle(n[0], n[1], n[2], Path.Direction.CW);
                p.op(hole, Path.Op.DIFFERENCE);
            } else if (c == 'G') cog(p, n[0], n[1], n[2], n[3], (int) n[4]);
            else if (c == 'T') for (int k = 0; k < n[4]; k++) {
                double a = 2 * Math.PI * k / n[4];
                p.moveTo(n[0] + n[2] * (float) Math.cos(a), n[1] + n[2] * (float) Math.sin(a));
                p.lineTo(n[0] + n[3] * (float) Math.cos(a), n[1] + n[3] * (float) Math.sin(a));
            }
        }
        return p;
    }

    /** Adds a wheel with n teeth between the two radii. */
    static void cog(Path p, float x, float y, float inner, float outer, int n) {
        float[] at = {-0.32f, -0.18f, 0.18f, 0.32f}, r = {inner, outer, outer, inner};
        for (int i = 0; i < n * 4; i++) {
            double a = 2 * Math.PI * (i / 4 + at[i % 4]) / n;
            float px = x + r[i % 4] * (float) Math.cos(a), py = y + r[i % 4] * (float) Math.sin(a);
            if (i == 0) p.moveTo(px, py);
            else p.lineTo(px, py);
        }
        p.close();
    }

    /** Only the symbol of an icon, without its tile. */
    static void symbol(Canvas c, String name, float left, float top, float size, int ink) {
        draw(c, name, left, top, size, ink, false);
    }

    /** Draws an icon into a square. The ink colours a symbol without a tile, and its opacity fades either kind. */
    static void draw(Canvas c, String name, float left, float top, float size, int ink) {
        draw(c, name, left, top, size, ink, true);
    }

    private static void draw(Canvas c, String name, float left, float top, float size, int ink, boolean tiled) {
        Path[] paths = PATHS.get(name);
        if (paths == null) {
            String[] shape = SHAPES.get(name);
            if (shape == null) return;
            PATHS.put(name, paths = new Path[]{path(shape[0]), path(shape[1])});
        }
        int alpha = Color.alpha(ink);
        Integer colour = tiled ? COLOURS.get(name) : null;
        c.save();
        c.translate(left, top);
        c.scale(size / 24, size / 24);
        PAINT.setStyle(Paint.Style.FILL);
        if (colour != null) {
            PAINT.setColor(0xFF000000);
            Shader shader = SHADERS.get(colour);
            if (shader == null) {
                shader = new LinearGradient(0, 0, 0, 24, mix(colour, 0xFFFFFFFF, 0.09f), colour, Shader.TileMode.CLAMP);
                SHADERS.put(colour, shader);
            }
            PAINT.setShader(shader);
            PAINT.setAlpha(alpha);
            if (plate == null) plate = DockActivity.Icons.squircle(0, 0, 24);
            c.drawPath(plate, PAINT);
            Shader rim = INKS.get(0);
            if (rim == null) INKS.put(0, rim = new LinearGradient(0, 0, 0, 24, new int[]{0x73FFFFFF, 0x14FFFFFF, 0x40FFFFFF},
                    null, Shader.TileMode.CLAMP));
            PAINT.setShader(rim);
            PAINT.setStyle(Paint.Style.STROKE);
            PAINT.setStrokeWidth(0.4f);
            c.drawPath(plate, PAINT);
            PAINT.setShader(null);
            c.scale(0.84f, 0.84f, 12, 12);   // the symbol stands clear of the tile's edge
        }
        String lines = SHAPES.get(name)[0];
        float width = lines.startsWith("W ") ? Float.parseFloat(lines.split(" ", 3)[1]) : colour == null ? 1.7f : 2;
        if (colour != null) {   // a soft shadow, then white that takes on a little of the tile's colour
            PAINT.setColor(alpha * 0x24 / 255 << 24);
            c.translate(0, 0.6f);
            paint(c, paths, width);
            c.translate(0, -0.6f);
            Shader white = INKS.get(colour);
            if (white == null) INKS.put(colour, white = new LinearGradient(0, 4, 0, 21, 0xFFFFFFFF, mix(0xFFFFFFFF, colour, 0.17f),
                    Shader.TileMode.CLAMP));
            PAINT.setColor(0xFF000000);
            PAINT.setShader(white);
            PAINT.setAlpha(alpha);
        } else PAINT.setColor(ink);
        paint(c, paths, width);
        PAINT.setShader(null);
        c.restore();
    }

    private static void paint(Canvas c, Path[] paths, float width) {
        PAINT.setStyle(Paint.Style.FILL);
        c.drawPath(paths[1], PAINT);
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setStrokeWidth(width);
        PAINT.setStrokeCap(Paint.Cap.ROUND);
        PAINT.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(paths[0], PAINT);
    }

    static int mix(int a, int b, float part) {
        int out = 0xFF;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int from = a >> shift & 0xFF, to = b >> shift & 0xFF;
            out = out << 8 | Math.round(from + (to - from) * part);
        }
        return out;
    }

    /** The icon as a picture with the same margin as app icons, for search results and alerts. */
    static Bitmap tile(String name) {
        Bitmap b = TILES.get(name);
        if (b == null) {
            float k = 0.5f, pad = DockActivity.Icons.PAD * k, core = DockActivity.Icons.CORE * k;
            int size = Math.round(core + 2 * pad);
            b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            draw(new Canvas(b), name, pad, pad, core, 0xFFFFFFFF);
            TILES.put(name, b);
        }
        return b;
    }
}
