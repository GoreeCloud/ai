import QtQuick
import QtQuick.Controls.Basic

AbstractButton {
    id: item
    property string drawing
    property bool current: false
    readonly property color front: current ? Theme.pine : Theme.text
    implicitHeight: 46
    focusPolicy: Qt.StrongFocus
    opacity: enabled ? 1 : 0.5
    Accessible.role: Accessible.PageTab
    Accessible.name: text
    Accessible.selected: current
    Keys.onReturnPressed: click()
    Keys.onEnterPressed: click()
    contentItem: Item {
        Icon {
            id: picture
            x: 14
            name: item.drawing
            color: item.front
            anchors.verticalCenter: parent.verticalCenter
        }
        Face {
            anchors { left: picture.right; leftMargin: 13; right: parent.right; verticalCenter: parent.verticalCenter }
            text: item.text
            color: item.front
            font.weight: item.current ? Font.DemiBold : Font.Medium
            wrapMode: Text.NoWrap
            elide: Text.ElideRight
        }
    }
    background: Rectangle {
        radius: 23
        color: item.current ? Theme.lime : item.hovered ? Theme.tonal : "transparent"
        border.width: item.visualFocus ? 2 : 0
        border.color: Theme.text
    }
}
