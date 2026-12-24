import QtQuick
import QtQuick.Controls.Basic

Rectangle {
    id: rail
    required property var shell
    readonly property var s: shell.s
    readonly property bool wait: s.screen === "finding" || s.screen === "answering"
    color: Theme.rail
    topLeftRadius: shell.corner
    bottomLeftRadius: shell.corner
    Row {
        x: 24
        y: 24
        spacing: 12
        Image { source: "qrc:/icons/ai-128.png"; width: 38; height: 38; sourceSize: Qt.size(76, 76); smooth: true; mipmap: true; Accessible.ignored: true }
        Face { text: "GoreeCloud AI"; font.pixelSize: 16; font.weight: Font.DemiBold; anchors.verticalCenter: parent.verticalCenter }
    }
    Column {
        x: 14
        y: 88
        width: parent.width - 28
        spacing: 4
        Repeater {
            model: [{ to: "ask", text: qsTr("Ask") }, { to: "record", text: qsTr("Sent before") }, { to: "connection", text: qsTr("Connection") }, { to: "settings", text: qsTr("Settings") }]
            NavItem {
                required property var modelData
                objectName: "nav-" + modelData.to
                width: parent.width
                text: modelData.text
                drawing: modelData.to
                enabled: !rail.wait
                current: ({ record: "record", connection: "connection", connect: "connection", settings: "settings" }[rail.s.screen] ?? "ask") === modelData.to
                onClicked: rail.shell.link.send({ "do": "go", "to": modelData.to })
            }
        }
    }
    Item {
        x: 24
        width: parent.width - 48
        height: 44
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 18
        ContextIcon { id: context; width: 34; anchors.verticalCenter: parent.verticalCenter }
        Column {
            anchors { left: context.right; leftMargin: 12; verticalCenter: parent.verticalCenter }
            Face { text: "Context"; font.pixelSize: 14; font.weight: Font.DemiBold }
            Face { text: !rail.s.context?.connected ? qsTr("Not connected") : rail.s.context.on ? qsTr("On") : qsTr("Off"); font.pixelSize: 14; color: Theme.soft }
        }
        AbstractButton {
            id: toggle
            objectName: "switch"
            visible: rail.s.context?.connected ?? false
            anchors { right: parent.right; verticalCenter: parent.verticalCenter }
            width: 52
            height: 44
            focusPolicy: Qt.StrongFocus
            readonly property bool on: rail.s.context?.on ?? false
            Accessible.role: Accessible.CheckBox
            Accessible.name: qsTr("Context")
            Accessible.checkable: true
            Accessible.checked: on
            Keys.onReturnPressed: click()
            Keys.onEnterPressed: click()
            onClicked: rail.shell.link.send({ "do": "switch", "on": !on })
            contentItem: Item {
                Rectangle {
                    y: 7
                    width: 52
                    height: 30
                    radius: 15
                    color: toggle.on ? Theme.action : Theme.tonal
                    border.width: toggle.visualFocus ? 2 : toggle.on ? 0 : 1
                    border.color: toggle.visualFocus ? Theme.text : Theme.soft
                    Rectangle {
                        x: toggle.on ? 26 : 4
                        y: 4
                        width: 22
                        height: 22
                        radius: 11
                        color: toggle.on ? Theme.actionText : Theme.soft
                        Behavior on x { NumberAnimation { duration: rail.shell.calm ? 0 : 140 } }
                    }
                }
            }
        }
    }
}
