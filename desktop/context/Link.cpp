#include "Link.h"
#include <QClipboard>
#include <QGuiApplication>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSysInfo>
#include <cerrno>
#include <unistd.h>

namespace {
constexpr qsizetype kMaxLine = 16 * 1024 * 1024;
}

Link::Link(int in, int out, QObject *parent)
    : QObject(parent), m_in(in), m_out(out), m_ready(in, QSocketNotifier::Read) {
    connect(&m_ready, &QSocketNotifier::activated, this, [this] { read(); });
}

void Link::set(const QVariantMap &state) {
    m_state = state;
    emit stateChanged();
}

void Link::read() {
    char part[65536];
    const ssize_t n = ::read(m_in, part, sizeof part);
    if (n < 0 && (errno == EINTR || errno == EAGAIN))
        return;
    if (n > 0)
        m_buffer.append(part, n);
    if (n <= 0 || m_buffer.size() > kMaxLine) {
        // GoreeCloud AI is gone. A window that cannot do anything must not stay.
        m_ready.setEnabled(false);
        emit ended();
        return;
    }
    for (qsizetype end; (end = m_buffer.indexOf('\n')) >= 0;) {
        const QJsonDocument line = QJsonDocument::fromJson(m_buffer.left(end));
        m_buffer.remove(0, end + 1);
        if (line.isObject())
            set(line.object().toVariantMap());
    }
}

void Link::send(const QVariantMap &message) {
    emit sent(message);
    const QByteArray line = QJsonDocument(QJsonObject::fromVariantMap(message)).toJson(QJsonDocument::Compact) + '\n';
    for (qsizetype at = 0; at < line.size();) {
        const ssize_t n = ::write(m_out, line.constData() + at, size_t(line.size() - at));
        if (n < 0 && errno == EINTR)
            continue;
        if (n <= 0)
            return;
        at += n;
    }
}

void Link::copy(const QString &text) { QGuiApplication::clipboard()->setText(text); }

QString Link::system() const {
    return QStringLiteral("GoreeCloud AI, in development\nQt %1\n%2, %3\n%4")
        .arg(QString::fromLatin1(qVersion()), QSysInfo::prettyProductName(), QSysInfo::currentCpuArchitecture(), QGuiApplication::platformName());
}
