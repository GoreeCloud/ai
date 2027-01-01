import QtQuick
import QtQuick.Shapes

Item {
    id: icon
    property string name
    property color color: Theme.text
    property real size: 21
    property real thickness: 1.9
    readonly property var paths: ({
        ask: "M4 6.5A2.5 2.5 0 0 1 6.5 4h11A2.5 2.5 0 0 1 20 6.5v7a2.5 2.5 0 0 1-2.5 2.5H11l-4.5 4v-4A2.5 2.5 0 0 1 4 13.5Z",
        record: "M3.5 12a8.5 8.5 0 1 1 17 0a8.5 8.5 0 1 1-17 0M12 7.5V12l3 2",
        connection: "M9 3.5v4M15 3.5v4M6.5 7.5h11v4a5.5 5.5 0 0 1-11 0ZM12 17v3.5",
        settings: "M4 7.5h8M18 7.5h2M4 16.5h2M12 16.5h8M12.2 7.5a2.8 2.8 0 1 1 5.6 0a2.8 2.8 0 1 1-5.6 0M6.2 16.5a2.8 2.8 0 1 1 5.6 0a2.8 2.8 0 1 1-5.6 0",
        search: "M4 10.5a6.5 6.5 0 1 1 13 0a6.5 6.5 0 1 1-13 0M15.5 15.5L20 20",
        yes: "M5 12.5l4.5 4.5L19 7.5", no: "M7 7l10 10M17 7L7 17",
        file: "M7 3.5h7l4.500 4.5v10.5a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-13a2 2 0 0 1 2-2ZM13.5 3.5V8.5h5",
        rule: "M5 6.5h14M5 12h14M5 17.5h8", warn: "M12 4L3 19.500h18ZM12 10v4.500M12 17v.1"
    })
    implicitWidth: size
    implicitHeight: size
    Accessible.ignored: true
    Shape {
        width: 24
        height: 24
        scale: icon.size / 24
        transformOrigin: Item.TopLeft
        preferredRendererType: Shape.CurveRenderer
        ShapePath {
            fillColor: "transparent"
            strokeColor: icon.color
            strokeWidth: icon.thickness
            capStyle: ShapePath.RoundCap
            joinStyle: ShapePath.RoundJoin
            PathSvg { path: icon.paths[icon.name] ?? "" }
        }
    }
}
