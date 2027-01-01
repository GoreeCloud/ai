import QtQuick

// One thing that the model gets.
Item {
    id: row
    property string icon
    property string title
    property string note
    property string side
    property bool wide: false
    height: wide ? 48 : 66
    Rectangle { width: parent.width; height: 1; color: Theme.line }
    Icon { id: picture; name: row.icon; size: 22; color: Theme.action; anchors.verticalCenter: parent.verticalCenter }
    Face { id: side; anchors { right: parent.right; verticalCenter: parent.verticalCenter } text: row.side; font.pixelSize: 14; color: Theme.soft; wrapMode: Text.NoWrap }
    Grid {
        anchors { left: picture.right; leftMargin: 13; verticalCenter: parent.verticalCenter }
        columns: row.wide ? 2 : 1
        columnSpacing: 12
        Face { id: head; width: Math.min(implicitWidth, row.width - 47 - side.width); text: row.title; font.weight: Font.DemiBold; wrapMode: Text.NoWrap; elide: Text.ElideRight }
        Face { width: Math.min(implicitWidth, row.width - 47 - (row.wide ? head.width + 12 : side.width)); text: row.note; font.pixelSize: row.wide ? 15 : 14; color: Theme.soft; wrapMode: Text.NoWrap; elide: Text.ElideRight }
    }
    Accessible.role: Accessible.StaticText
    Accessible.name: [title, note, side].filter(x => x).join(", ")
}
