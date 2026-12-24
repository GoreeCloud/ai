import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Dialogs

FocusScope {
    id: connect
    required property var shell
    readonly property var s: shell.s
    function go() { shell.link.send({ "do": "connect", "program": program.text, "home": home.text, "key_file": key.text }) }
    component Place: Column {
        id: place
        property string label
        property bool folder: false
        property alias text: input.text
        property alias input: input
        property string name
        width: parent.width
        spacing: 6
        Face { text: place.label; font.weight: Font.DemiBold }
        Rectangle {
            width: parent.width
            height: 52
            radius: 16
            color: Theme.dark ? Theme.sheet : Theme.tint
            border.width: input.activeFocus ? 2 : 0
            border.color: Theme.action
            TextField {
                id: input
                objectName: place.name
                anchors { left: parent.left; right: choose.left; top: parent.top; bottom: parent.bottom }
                leftPadding: 16
                color: Theme.text
                selectionColor: Theme.lime
                selectedTextColor: Theme.pine
                font.pixelSize: 16
                background: null
                Accessible.name: place.label
                onAccepted: connect.go()
            }
            AbstractButton {
                id: choose
                anchors.right: parent.right
                width: 88
                height: 52
                Accessible.name: qsTr("Choose") + ", " + place.label
                Keys.onReturnPressed: click()
                onClicked: place.folder ? folders.open() : files.open()
                contentItem: Face { text: qsTr("Choose"); color: Theme.action; font.weight: Font.DemiBold; horizontalAlignment: Text.AlignHCenter; verticalAlignment: Text.AlignVCenter; font.underline: choose.visualFocus || choose.hovered }
            }
        }
        FileDialog { id: files; title: place.label; onAccepted: input.text = decodeURIComponent(selectedFile.toString().replace(/^file:\/\//, "")) }
        FolderDialog { id: folders; title: place.label; onAccepted: input.text = decodeURIComponent(selectedFolder.toString().replace(/^file:\/\//, "")) }
    }
    Rectangle { anchors.fill: parent; color: Theme.canvas; topRightRadius: connect.shell.corner; bottomRightRadius: connect.shell.corner }
    Column {
        anchors { left: parent.left; right: panel.left; leftMargin: connect.shell.edge; rightMargin: 48; top: parent.top; topMargin: Math.max(48, connect.height * 0.12) }
        spacing: 18
        Column {
            width: parent.width
            spacing: 8
            bottomPadding: 8
            Face { width: parent.width; text: qsTr("Connect to Context"); font.pixelSize: 36; font.weight: Font.Bold; font.letterSpacing: -0.8; lineHeight: 1 }
            Face { objectName: "connect-note"; width: parent.width; text: connect.s.message || qsTr("Context's setup guide says where these are. Only their places are saved, never the key itself."); font.pixelSize: 17; color: connect.s.message ? Theme.danger : Theme.soft; Accessible.role: connect.s.message ? Accessible.AlertMessage : Accessible.StaticText; Accessible.name: text }
        }
        Place { id: program; name: "program"; label: qsTr("Context program"); input.focus: true }
        Place { id: home; name: "home"; label: qsTr("Agent's folder"); folder: true }
        Place { id: key; name: "key_file"; label: qsTr("Agent's key file") }
        Item { width: 1; height: 2 }
        Pill { objectName: "connect"; strong: true; text: qsTr("Connect"); onClicked: connect.go() }
    }
    Rectangle {
        id: panel
        anchors { right: parent.right; top: parent.top; bottom: parent.bottom }
        width: Math.min(380, connect.width * 0.4)
        color: Theme.field
        topRightRadius: connect.shell.corner
        bottomRightRadius: connect.shell.corner
        Item {
            anchors.fill: parent
            clip: true
            Art { x: parent.width - 330; y: 40; width: 520 }
        }
        Column {
            anchors { left: parent.left; right: parent.right; bottom: parent.bottom; margins: 40; bottomMargin: 44 }
            spacing: 8
            ContextIcon { width: 190 }
            Item { width: 1; height: 18 }
            Face { width: parent.width; text: qsTr("Off until you say so"); color: Theme.fieldText; font.pixelSize: 26; font.weight: Font.Bold; font.letterSpacing: -0.4 }
            Face { width: parent.width; text: qsTr("After connecting, you turn Context on yourself. Each question still asks you first."); color: Theme.fieldSoft; font.pixelSize: 16 }
        }
    }
}
