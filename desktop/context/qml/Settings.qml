import QtQuick
import QtQuick.Controls.Basic

FocusScope {
    id: page
    required property var shell
    readonly property var s: shell.s
    property bool copied: false
    component Line: Item {
        id: line
        property string title
        property string note
        default property alias extra: slot.data
        width: parent.width
        height: Math.max(68, words.height + 24)
        Rectangle { width: parent.width; height: 1; color: Theme.line }
        Column {
            id: words
            anchors { left: parent.left; right: slot.left; rightMargin: 24; verticalCenter: parent.verticalCenter }
            Face { width: parent.width; text: line.title; font.pixelSize: 16; font.weight: Font.DemiBold }
            Face { width: parent.width; text: line.note; color: Theme.soft }
        }
        Row { id: slot; anchors { right: parent.right; verticalCenter: parent.verticalCenter } }
    }
    component Head: Face { font.pixelSize: 18; font.weight: Font.Bold; topPadding: 26; bottomPadding: 12 }
    Rectangle { anchors.fill: parent; color: Theme.canvas; topRightRadius: page.shell.corner; bottomRightRadius: page.shell.corner }
    Face { id: title; x: page.shell.edge; y: 64; text: qsTr("Settings"); font.pixelSize: 36; font.weight: Font.Bold; font.letterSpacing: -0.8; lineHeight: 1 }
    Flickable {
        anchors { left: title.left; right: parent.right; rightMargin: page.shell.edge; top: title.bottom; bottom: parent.bottom; bottomMargin: 28 }
        id: roll
        contentHeight: lines.height
        ScrollBar.vertical: ScrollBar { policy: roll.contentHeight > roll.height ? ScrollBar.AlwaysOn : ScrollBar.AlwaysOff; contentItem: Rectangle { implicitWidth: 8; radius: 4; color: Theme.hole } }
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        Column {
            id: lines
            width: parent.width - (roll.contentHeight > roll.height ? 20 : 0)
            Head { text: qsTr("Look") }
            Line {
                title: qsTr("Colors")
                note: page.s.message || qsTr("Follows the computer unless you choose")
                Choice { objectName: "look"; focus: true; value: page.s.look ?? "computer"; options: [{ value: "computer", text: qsTr("Like the computer") }, { value: "light", text: qsTr("Light") }, { value: "dark", text: qsTr("Dark") }]; onChosen: v => page.shell.link.send({ "do": "look", "to": v }) }
            }
            Head { text: qsTr("Screenshots") }
            Line { title: qsTr("Pictures of this window"); note: qsTr("Linux lets other programs take them. GoreeCloud AI cannot block that here.") }
            Head { text: qsTr("Support") }
            Line { title: qsTr("Report a problem"); note: qsTr("Not available yet. There is no private place to send a report to.") }
            Line { title: qsTr("Help"); note: qsTr("How Context finds files, and what the model gets. Opens in your browser."); Pill { small: true; text: qsTr("Open the guide"); onClicked: Qt.openUrlExternally("https://github.com/GoreeCloud/ai/blob/main/docs/CONTEXT.md") } }
            Line { title: qsTr("Version"); note: qsTr("In development"); Pill { objectName: "details"; small: true; text: page.copied ? qsTr("Copied") : qsTr("Copy details"); onClicked: { page.shell.link.copy(page.shell.link.system()); page.copied = true } } }
        }
    }
}
