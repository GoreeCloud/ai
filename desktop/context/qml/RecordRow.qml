import QtQuick

// One line of the record.
Item {
    id: row
    required property var modelData
    property bool sizes: false
    height: sizes ? 53 : 47
    Rectangle { width: parent.width; height: 1; color: Theme.line }
    Icon { id: mark; name: row.modelData.done ? "yes" : row.modelData.sent ? "warn" : "no"; size: 22; thickness: 2.2; color: row.modelData.done ? Theme.action : Theme.soft; anchors.verticalCenter: parent.verticalCenter }
    readonly property real unit: (width - 40) / 100
    Face { x: 40; width: row.unit * (row.sizes ? 34 : 42) - 14; anchors.verticalCenter: parent.verticalCenter; text: row.modelData.files || qsTr("None"); font.weight: Font.Medium; color: row.modelData.files ? Theme.text : Theme.soft; elide: Text.ElideRight; wrapMode: Text.NoWrap }
    Face { x: 40 + row.unit * (row.sizes ? 34 : 42); width: row.unit * (row.sizes ? 30 : 33) - 14; anchors.verticalCenter: parent.verticalCenter; text: row.modelData.result; elide: Text.ElideRight; wrapMode: Text.NoWrap }
    Face { x: 40 + row.unit * (row.sizes ? 64 : 75); width: row.unit * (row.sizes ? 25 : 25) - (row.sizes ? 14 : 0); horizontalAlignment: row.sizes ? Text.AlignLeft : Text.AlignRight; anchors.verticalCenter: parent.verticalCenter; text: row.modelData.when; color: Theme.soft; elide: Text.ElideRight; wrapMode: Text.NoWrap }
    Face { visible: row.sizes; x: 40 + row.unit * 88; width: row.unit * 12; horizontalAlignment: Text.AlignRight; anchors.verticalCenter: parent.verticalCenter; text: row.modelData.size; color: Theme.soft; wrapMode: Text.NoWrap }
    Accessible.role: Accessible.StaticText
    Accessible.name: [modelData.files || qsTr("None"), modelData.result, modelData.when, modelData.size].join(", ")
}
