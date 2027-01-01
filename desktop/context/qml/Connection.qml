import QtQuick

FocusScope {
    id: page
    required property var shell
    readonly property var s: shell.s
    Rectangle { anchors.fill: parent; color: Theme.canvas; topRightRadius: page.shell.corner; bottomRightRadius: page.shell.corner }
    Item { anchors.fill: parent; clip: true; visible: !page.shell.tight; Art { x: parent.width - 360; y: parent.height - 430; width: 420; page: Theme.dark ? Theme.rail : Theme.tint; piece: Theme.lime } }
    Column {
        x: page.shell.edge
        y: 64
        width: Math.min(620, parent.width - 112)
        spacing: 8
        Face { text: qsTr("Connection"); font.pixelSize: 36; font.weight: Font.Bold; font.letterSpacing: -0.8; lineHeight: 1 }
        Face { width: parent.width; text: page.s.message || qsTr("To use another Context, disconnect this one first. The record stays."); font.pixelSize: 17; color: Theme.soft }
        Item { width: 1; height: 20 }
        Repeater {
            model: page.s.context?.connected ? [[qsTr("Context program"), page.s.context.program], [qsTr("Agent's folder"), page.s.context.folder]] : []
            Item {
                id: row
                required property var modelData
                width: parent.width
                height: names.height + 30
                Rectangle { width: parent.width; height: 1; color: Theme.line }
                Column {
                    id: names
                    y: 15
                    width: parent.width
                    spacing: 3
                    Face { text: row.modelData[0]; font.weight: Font.DemiBold }
                    Face { width: parent.width; text: row.modelData[1]; color: Theme.soft; wrapMode: Text.WrapAnywhere }
                }
            }
        }
        Item {
            visible: page.s.context?.connected ?? false
            width: parent.width
            height: most.height + 30
            Rectangle { width: parent.width; height: 1; color: Theme.line }
            Column {
                id: most
                y: 15
                width: parent.width
                spacing: 3
                Face { text: qsTr("Most for one question"); font.weight: Font.DemiBold }
                Face { width: parent.width; text: qsTr("More lets longer rules go along and finds more in your files. Answers take longer. Your policy can allow less."); color: Theme.soft }
                Item { width: 1; height: 8 }
                Choice { objectName: "amount"; value: page.s.context?.amount ?? ""; options: page.s.context?.amounts ?? []; onChosen: v => page.shell.link.send({ "do": "allow", "to": v }) }
            }
        }
        Item { width: 1; height: 8 }
        Pill { objectName: "disconnect"; focus: true; visible: page.s.context?.connected ?? false; text: qsTr("Disconnect"); onClicked: page.shell.link.send({ "do": "disconnect" }) }
        Pill { visible: !(page.s.context?.connected ?? false); strong: true; text: qsTr("Connect to Context"); onClicked: page.shell.link.send({ "do": "go", "to": "ask" }) }
    }
}
