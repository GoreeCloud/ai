import QtQuick
import QtQuick.Controls.Basic

AbstractButton {
    id: pill
    property bool strong: false
    property bool small: false
    property string drawing
    property color back: strong ? Theme.action : Theme.tonal
    property color front: strong ? Theme.actionText : Theme.text
    property color ring: Theme.text
    implicitHeight: small ? 44 : 56
    implicitWidth: content.implicitWidth + (small ? 40 : 56)
    focusPolicy: Qt.StrongFocus
    opacity: enabled ? 1 : 0.45
    Accessible.name: text
    Keys.onReturnPressed: click()
    Keys.onEnterPressed: click()
    contentItem: Item {
        Row {
            id: content
            anchors.centerIn: parent
            spacing: 12
            Icon {
                visible: pill.drawing.length > 0
                name: pill.drawing
                size: 22
                thickness: 2.2
                color: pill.front
                anchors.verticalCenter: parent.verticalCenter
            }
            Face {
                text: pill.text
                color: pill.front
                font.pixelSize: pill.small ? 15 : 17
                font.weight: Font.DemiBold
                wrapMode: Text.NoWrap
                anchors.verticalCenter: parent.verticalCenter
            }
        }
    }
    background: Rectangle {
        radius: height / 2
        color: pill.down ? Qt.darker(pill.back, 1.12) : pill.hovered ? Qt.darker(pill.back, 1.05) : pill.back
        Rectangle {
            visible: pill.visualFocus
            anchors.fill: parent
            anchors.margins: -4
            radius: height / 2
            color: "transparent"
            border.width: 2
            border.color: pill.ring
        }
    }
}
