// The real window with a hand on the mouse and keyboard. It takes the place of
// the program in tests, follows the steps in $ROBOT, and saves pictures.
#include "Link.h"
#include "Look.h"
#include "gc-ui/SystemGeometryAdapter.h"
#include <QFile>
#include <QGuiApplication>
#include <QClipboard>
#include <QIcon>
#include <QQmlApplicationEngine>
#include <QQuickItem>
#include <QQuickWindow>
#include <QTest>
#include <csignal>
#include <cstdio>

static int faults = 0;
static void handler(QtMsgType type, const QMessageLogContext &, const QString &text) {
    std::fprintf(stderr, "qt: %s\n", qPrintable(text));
    if (type != QtDebugMsg && type != QtInfoMsg)
        ++faults;
}

int main(int argc, char **argv) {
    std::signal(SIGPIPE, SIG_IGN);
    qInstallMessageHandler(handler);
    QGuiApplication app(argc, argv);
    useFont();
    Link link(0, 1);
    Gwf::SystemGeometryAdapter geometry;
    QQmlApplicationEngine engine;
    engine.setInitialProperties({{QStringLiteral("link"), QVariant::fromValue(&link)}, {QStringLiteral("geometry"), QVariant::fromValue(&geometry)}});
    engine.loadFromModule("GoreeCloudAI", "Main");
    if (engine.rootObjects().isEmpty())
        return 1;
    auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().constFirst());
    geometry.bind(window);
    window->show();
    QFile file(qEnvironmentVariable("ROBOT"));
    if (!file.open(QIODevice::ReadOnly) || !QTest::qWaitForWindowExposed(window))
        return 2;
    const auto fail = [](const QString &why) { std::fprintf(stderr, "ROBOT FAILED: %s\n", qPrintable(why)); std::_Exit(4); };
    const auto find = [&](const QString &name) -> QQuickItem * {
        QList<QQuickItem *> items{window->contentItem()};
        for (qsizetype i = 0; i < items.size(); ++i) {
            if (!items[i]->isVisible())
                continue;
            if (items[i]->objectName() == name && items[i]->width() > 0)
                return items[i];
            items += items[i]->childItems();
        }
        return nullptr;
    };
    const auto screen = [&] { return link.state().value(QStringLiteral("screen")).toString(); };
    link.send({{QStringLiteral("do"), QStringLiteral("ready")}});
    for (const QString &line : QString::fromUtf8(file.readAll()).split(u'\n', Qt::SkipEmptyParts)) {
        const QString verb = line.section(u' ', 0, 0), rest = line.section(u' ', 1);
        const QString name = rest.section(u' ', 0, 0), more = rest.section(u' ', 1);
        std::fprintf(stderr, "step: %s\n", qPrintable(line.left(120)));
        if (verb == u"screen") {
            if (!QTest::qWaitFor([&] { return screen() == name; }, more.isEmpty() ? 20000 : more.toInt()))
                fail(QStringLiteral("wanted %1, on %2").arg(name, screen()));
            QTest::qWait(150);
        } else if (verb == u"pause") {
            QTest::qWait(rest.toInt());
        } else if (verb == u"size") {
            window->resize(name.toInt(), more.toInt());
            QTest::qWait(200);
        } else if (verb == u"click" || verb == u"enabled") {
            QQuickItem *item = nullptr;
            if (!QTest::qWaitFor([&] { item = find(name); return item != nullptr; }, 3000))
                fail(QStringLiteral("no ") + name);
            if (verb == u"enabled") {
                if (!QTest::qWaitFor([&] { item = find(name); return item && item->isEnabled() == (more == u"yes"); }, more == u"yes" ? 5000 : 1))
                    fail(line);
                continue;
            }
            QTest::mouseClick(window, Qt::LeftButton, {}, item->mapToScene(QPointF(item->width() / 2, item->height() / 2)).toPoint());
            QTest::qWait(60);
        } else if (verb == u"whole") {
            QQuickItem *item = nullptr;
            if (!QTest::qWaitFor([&] { item = find(name); return item && !item->property("truncated").toBool(); }, 1000))
                fail(line + (item ? QStringLiteral(", but it is cut off") : QStringLiteral(", but it is absent")));
        } else if (verb == u"room") {
            QQuickItem *item = nullptr;
            if (!QTest::qWaitFor([&] { item = find(name); return item && item->height() >= more.toInt(); }, 1000))
                fail(line + (item ? QStringLiteral(", but it has %1").arg(item->height()) : QStringLiteral(", but it is absent")));
        } else if (verb == u"absent") {
            if (!QTest::qWaitFor([&] { return !find(name); }, 5000))
                fail(line);
        } else if (verb == u"type") {
            QQuickItem *item = find(name);
            if (!item)
                fail(QStringLiteral("no ") + name);
            item->forceActiveFocus();
            item->setProperty("text", QString(more).replace(QStringLiteral("\\n"), QStringLiteral("\n")));
            QTest::qWait(60);
        } else if (verb == u"key") {
            QTest::keyClick(window, Qt::Key(QKeySequence(rest)[0].key()), QKeySequence(rest)[0].keyboardModifiers());
            QTest::qWait(60);
        } else if (verb == u"focus") {
            QQuickItem *item = window->activeFocusItem();
            if (!item || item->objectName() != rest)
                fail(line + QStringLiteral(", but it is on ") + (item ? item->objectName() + u' ' + QString::fromLatin1(item->metaObject()->className()) : QStringLiteral("nothing")));
        } else if (verb == u"text") {
            QQuickItem *item = nullptr;
            if (!QTest::qWaitFor([&] { item = find(name); return item && item->property("text").toString().contains(more); }, 5000))
                fail(line + QStringLiteral(", but: ") + (item ? item->property("text").toString() : QStringLiteral("absent")));
        } else if (verb == u"clipboard") {
            if (!QGuiApplication::clipboard()->text().contains(rest))
                fail(line);
        } else if (verb == u"shot") {
            QTest::qWait(250);
            if (!window->grabWindow().save(rest))
                fail(line);
        } else if (verb == u"close") {
            window->close();
            QTest::qWait(100);
        } else if (verb == u"gone") {
            if (window->isVisible())
                fail(line);
        } else {
            fail(line);
        }
    }
    std::fprintf(stderr, "ROBOT DONE, %d faults\n", faults);
    std::_Exit(faults ? 5 : 0);
}
