import QtQuick

FocusScope {
    id: wait
    required property var shell
    readonly property var s: shell.s
    readonly property bool answering: s.screen === "answering"
    property int seconds: 0
    function some(n, one, more) { return n === 1 ? one : more.arg(n) }
    readonly property string has: [qsTr("your question"), (s.review?.files ?? 0) ? some(s.review.files, qsTr("1 file"), qsTr("%1 files")) : "", (s.review?.rules ?? 0) ? some(s.review.rules, qsTr("1 rule"), qsTr("%1 rules")) : ""].filter(x => x).join(", ").replace(/, ([^,]*)$/, qsTr(" and") + " $1")
    onAnsweringChanged: seconds = 0
    Timer { interval: 1000; running: true; repeat: true; onTriggered: wait.seconds++ }
    Rectangle { anchors.fill: parent; color: Theme.field; topRightRadius: wait.shell.corner; bottomRightRadius: wait.shell.corner }
    Item {
        anchors.fill: parent
        clip: true
        Art {
            x: parent.width - 580
            y: Math.min(60, parent.height - 640)
            width: 430
            piece: Theme.lime
            SequentialAnimation on slide {
                running: !wait.shell.calm
                loops: Animation.Infinite
                NumberAnimation { from: 40; to: 0; duration: 2000; easing.type: Easing.InOutCubic }
                PauseAnimation { duration: 500 }
                NumberAnimation { from: 0; to: 40; duration: 2000; easing.type: Easing.InOutCubic }
            }
        }
        Column {
            anchors { left: parent.left; right: parent.right; bottom: parent.bottom; margins: wait.shell.edge }
            spacing: 10
            Face { width: parent.width; text: wait.answering ? qsTr("The model is answering") : qsTr("Looking in your files"); color: Theme.fieldText; font.pixelSize: 44; font.weight: Font.Bold; font.letterSpacing: -1; lineHeight: 1; Accessible.role: Accessible.AlertMessage; Accessible.name: text }
            Face { width: parent.width; bottomPadding: 16; font.pixelSize: 17; color: wait.s.message ? Theme.lime : Theme.fieldSoft; text: wait.s.message || (wait.answering ? qsTr("It has %1. A slow computer can need several minutes. You can close this window to stop waiting.").arg(wait.has) : qsTr("Nothing has been sent to the model.")) }
            Item {
                width: parent.width
                height: 24
                Rectangle {
                    id: track
                    anchors { left: parent.left; right: clock.left; rightMargin: 18; verticalCenter: parent.verticalCenter }
                    height: 6
                    radius: 3
                    color: Theme.fieldPiece
                    clip: true
                    Rectangle {
                        id: run
                        width: track.width * 0.22
                        height: 6
                        radius: 3
                        color: Theme.lime
                        NumberAnimation on x { running: !wait.shell.calm; loops: Animation.Infinite; from: -track.width * 0.22; to: track.width; duration: 2200 }
                    }
                }
                Face { id: clock; anchors { right: parent.right; verticalCenter: parent.verticalCenter } text: wait.some(wait.seconds, qsTr("1 second"), qsTr("%1 seconds")); color: Theme.fieldText; font.pixelSize: 17; font.weight: Font.DemiBold; wrapMode: Text.NoWrap }
            }
        }
    }
}
