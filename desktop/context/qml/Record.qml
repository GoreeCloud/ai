import QtQuick
import QtQuick.Controls.Basic

FocusScope {
    id: record
    required property var shell
    readonly property var s: shell.s
    Rectangle { anchors.fill: parent; color: Theme.canvas; topRightRadius: record.shell.corner; bottomRightRadius: record.shell.corner }
    Face { id: title; x: record.shell.edge; y: 64; text: qsTr("Sent before"); font.pixelSize: 36; font.weight: Font.Bold; font.letterSpacing: -0.8; lineHeight: 1 }
    Face { id: note; anchors { left: title.left; right: parent.right; rightMargin: record.shell.edge; top: title.bottom; topMargin: 8 } text: record.s.message || qsTr("Your questions, the answers and the text of your files are never kept here."); font.pixelSize: 17; color: Theme.soft }
    Item {
        id: head
        visible: list.count > 0
        anchors { left: title.left; right: parent.right; rightMargin: record.shell.edge; top: note.bottom; topMargin: 26 }
        height: 30
        readonly property real unit: (width - 40) / 100
        Repeater {
            model: [[0, qsTr("Files")], [34, qsTr("Result")], [64, qsTr("When")]]
            Face { required property var modelData; x: 40 + head.unit * modelData[0]; text: modelData[1]; font.pixelSize: 14; color: Theme.soft }
        }
        Face { anchors.right: parent.right; text: qsTr("Size"); font.pixelSize: 14; color: Theme.soft }
    }
    ListView {
        id: list
        objectName: "rows"
        anchors { left: title.left; right: parent.right; rightMargin: record.shell.edge - 20; top: head.bottom; bottom: remove.top; bottomMargin: 16 }
        model: record.s.rows ?? []
        clip: true
        activeFocusOnTab: true
        boundsBehavior: Flickable.StopAtBounds
        Keys.onDownPressed: contentY = Math.min(Math.max(0, contentHeight - height), contentY + 53)
        Keys.onUpPressed: contentY = Math.max(0, contentY - 53)
        ScrollBar.vertical: ScrollBar { policy: list.contentHeight > list.height ? ScrollBar.AlwaysOn : ScrollBar.AlwaysOff; contentItem: Rectangle { implicitWidth: 8; radius: 4; color: list.activeFocus ? Theme.action : Theme.hole } }
        delegate: RecordRow { width: ListView.view.width - 20; sizes: true }
    }
    Column {
        visible: list.count === 0
        anchors { left: title.left; top: note.bottom; topMargin: 48 }
        spacing: 8
        Face { text: qsTr("Nothing yet"); font.pixelSize: 26; font.weight: Font.Bold }
        Face { text: qsTr("Each question leaves one line here: which files, when, and what came of it."); font.pixelSize: 17; color: Theme.soft }
    }
    Art { visible: list.count === 0; anchors { right: parent.right; rightMargin: -30; bottom: parent.bottom; bottomMargin: 20 } width: 380; page: Theme.dark ? Theme.rail : Theme.tint; piece: "transparent"; edge: Theme.hole }
    AbstractButton {
        id: remove
        objectName: "clear"
        anchors { left: title.left; bottom: parent.bottom; bottomMargin: 34 }
        visible: list.count > 0
        implicitHeight: 48
        implicitWidth: label.implicitWidth
        Accessible.name: label.text
        Keys.onReturnPressed: click()
        onClicked: record.shell.message.ask({ title: qsTr("Delete this record?"), note: qsTr("You will no longer see what was sent before. This cannot be undone."), yes: qsTr("Delete"), no: qsTr("Keep it"), then: () => record.shell.link.send({ "do": "clear" }) })
        contentItem: Item { Face { id: label; anchors.verticalCenter: parent.verticalCenter; text: qsTr("Delete this record"); color: Theme.danger; font.pixelSize: 16; font.weight: Font.DemiBold; font.underline: remove.visualFocus || remove.hovered; wrapMode: Text.NoWrap } }
    }
}
