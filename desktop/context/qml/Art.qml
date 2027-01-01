import QtQuick
import QtQuick.Shapes

// The page and the piece of the approved Context icon.
Item {
    id: art
    property color page: Theme.fieldArt
    property color piece: Theme.fieldPiece
    property color edge: "transparent"
    property real slide: 0
    width: 400
    height: width
    Accessible.ignored: true
    Shape {
        width: 128
        height: 128
        scale: art.width / 128
        transformOrigin: Item.TopLeft
        preferredRendererType: Shape.CurveRenderer
        ShapePath {
            strokeWidth: -1
            fillColor: art.page
            PathSvg { path: "M37 14h37l30 30v55a10 10 0 0 1-10 10H37a10 10 0 0 1-10-10V24a10 10 0 0 1 10-10Z" }
        }
    }
    Shape {
        x: art.slide
        y: art.slide
        width: 128
        height: 128
        scale: art.width / 128
        transformOrigin: Item.TopLeft
        preferredRendererType: Shape.CurveRenderer
        ShapePath {
            fillColor: art.piece
            strokeColor: art.edge
            strokeWidth: art.edge.a > 0 ? 1.4 : -1
            strokeStyle: ShapePath.DashLine
            dashPattern: [3, 3]
            PathSvg { path: "M62 62H77a8 8 0 1 1 11 0H104V99a10 10 0 0 1-10 10H62V92a8 8 0 1 1 0-11Z" }
        }
    }
}
