import QtQuick
import QtQuick.Controls.Basic

// A few choices side by side; one is always chosen.
Rectangle {
    id: choice
    property var options: []
    property string value
    signal chosen(string value)
    implicitWidth: row.implicitWidth
    implicitHeight: 44
    radius: 22
    color: Theme.tonal
    Row {
        id: row
        Repeater {
            model: choice.options
            AbstractButton {
                id: part
                required property var modelData
                readonly property bool current: modelData.value === choice.value
                objectName: "choice-" + modelData.value
                height: 44
                width: label.implicitWidth + 36
                focusPolicy: Qt.StrongFocus
                Accessible.role: Accessible.RadioButton
                Accessible.name: modelData.text
                Accessible.checked: current
                Keys.onReturnPressed: click()
                Keys.onEnterPressed: click()
                onClicked: choice.chosen(modelData.value)
                contentItem: Item {
                    Face {
                        id: label
                        anchors.centerIn: parent
                        text: part.modelData.text
                        wrapMode: Text.NoWrap
                        color: part.current ? Theme.actionText : Theme.text
                        font.weight: part.current ? Font.DemiBold : Font.Medium
                    }
                }
                background: Rectangle {
                    radius: 22
                    color: part.current ? Theme.action : "transparent"
                    border.width: part.visualFocus ? 2 : 0
                    border.color: part.current ? Theme.lime : Theme.text
                }
            }
        }
    }
}
