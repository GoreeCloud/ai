pragma Singleton
import QtQuick

// The colors that the founder approved for GoreeCloud AI and for this window.
QtObject {
    property bool dark: false
    readonly property color canvas: dark ? "#0A1711" : "#FFFFFF"
    readonly property color rail: dark ? "#10231A" : "#F1F6F2"
    readonly property color text: dark ? "#ECF5F0" : "#0F241B"
    readonly property color soft: dark ? "#A3BAAF" : "#50655B"
    readonly property color line: dark ? "#1F3A2E" : "#DEE9E2"
    readonly property color tint: dark ? "#07110C" : "#EEF5F0"
    readonly property color tonal: dark ? "#1C3A2D" : "#DDEAE2"
    readonly property color action: dark ? "#CDF56A" : "#0E5C40"
    readonly property color actionText: dark ? "#09281C" : "#FFFFFF"
    readonly property color sheet: dark ? "#13281F" : "#FFFFFF"
    readonly property color fold: dark ? "#28493A" : "#CFE3D7"
    readonly property color mark: dark ? "#355A1E" : "#DDF7A0"
    readonly property color danger: dark ? "#FFB4AB" : "#B3261E"
    readonly property color field: dark ? "#0B4B34" : "#0E5C40"
    readonly property color fieldArt: dark ? "#0F573D" : "#146B4B"
    readonly property color fieldPiece: dark ? "#166146" : "#1B7353"
    readonly property color fieldText: "#FFFFFF"
    readonly property color fieldSoft: "#E1F5EA"
    readonly property color lime: "#CDF56A"
    readonly property color pine: "#09281C"
    readonly property color hole: dark ? "#2C4A3B" : "#8DB39F"
    readonly property color page: dark ? "#10231A" : "#FFFFFF"
    // GoreeCloud UI window buttons: close, minimize, maximize.
    readonly property var nodes: ["#B62F4B", "#9C5F13", "#087E78"]
    readonly property var nodesOnDark: ["#F16C82", "#F0B64C", "#45CBC1"]
}
