#include "Link.h"
#include "Look.h"
#include "gc-ui/SystemGeometryAdapter.h"
#include <QGuiApplication>
#include <QIcon>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickWindow>
#include <csignal>

int main(int argc, char **argv) {
    std::signal(SIGPIPE, SIG_IGN);
    QGuiApplication app(argc, argv);
    app.setApplicationName(QStringLiteral("goreecloud-ai-context"));
    app.setApplicationDisplayName(QStringLiteral("GoreeCloud AI"));
    app.setDesktopFileName(QStringLiteral("com.goreecloud.ai"));
    app.setWindowIcon(QIcon(QStringLiteral(":/icons/ai-128.png")));
    useFont();
    Link link(0, 1);
    Gwf::SystemGeometryAdapter geometry;
    QQmlApplicationEngine engine;
    engine.setInitialProperties({{QStringLiteral("link"), QVariant::fromValue(&link)}, {QStringLiteral("geometry"), QVariant::fromValue(&geometry)}});
    engine.loadFromModule("GoreeCloudAI", "Main");
    if (engine.rootObjects().isEmpty())
        return 1;
    auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().constFirst());
    QObject::connect(&link, &Link::ended, window, [window] { window->setProperty("over", true); window->close(); });
    geometry.bind(window);
    window->show();
    link.send({{QStringLiteral("do"), QStringLiteral("ready")}});
    return app.exec();
}
