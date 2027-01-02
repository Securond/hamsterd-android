#include <cstdlib>
#include <memory>
#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include "controller.h"
#include "logger.h"

static QString curlEscape(const QString &value)
{
    QString out = value;
    out.replace('\\', "\\\\");
    out.replace('"', "\\\"");
    out.replace('\n', " ");
    out.replace('\r', " ");
    return out;
}

static QString jsonString(const QJsonValue &value)
{
    if (value.isString())
        return value.toString();
    if (value.isDouble())
        return QString::number(value.toDouble(), 'g', 15);
    if (value.isBool())
        return value.toBool() ? "true" : "false";
    return QString();
}

Controller::Controller(const QString &configFile) : HOMEd(SERVICE_VERSION, configFile, true), m_heartbeatTimer(new QTimer(this))
{
    m_apiBase = getConfig()->value("push/api_base", "https://push.bond-ma.ru").toString();
    m_installId = getConfig()->value("push/install_id").toString();
    m_key = getConfig()->value("push/key").toString();
    m_caFile = getConfig()->value("push/ca_file", "/etc/ssl/certs/ca-certificates.crt").toString();

    m_topicRegister = getConfig()->value("push/topic_register", mqttTopic("push/register")).toString();
    m_topicNotify = getConfig()->value("push/topic_notify", mqttTopic("push/notify")).toString();
    m_topicAgent = getConfig()->value("push/topic_agent", mqttTopic("push/agent")).toString();
    m_topicLastRegister = getConfig()->value("push/topic_last_register", mqttTopic("push/last_register")).toString();
    m_topicPing = getConfig()->value("push/topic_ping", mqttTopic("push/ping")).toString();

    m_curl = QFile::exists("/usr/bin/curl") ? QString("/usr/bin/curl") : QString("curl");

    if (m_key.isEmpty())
    {
        logWarning << "push/key is not configured, exiting";
        ::exit(EXIT_FAILURE);
    }

    // will на топик статуса агента, как у python-агента: {"online":false}, retain
    QMqttClient *client = findChild <QMqttClient *> ();

    if (client)
    {
        client->setWillTopic(m_topicAgent);
        client->setWillMessage(QByteArray("{\"online\":false}"));
        client->setWillRetain(true);
    }

    connect(m_heartbeatTimer, &QTimer::timeout, this, &Controller::heartbeat);

    logInfo << "API base is" << m_apiBase;
    logInfo << "Agent topics are" << m_topicRegister << m_topicNotify << m_topicAgent << m_topicLastRegister;
}

void Controller::quit(void)
{
    m_heartbeatTimer->stop();
    mqttPublish(m_topicAgent, QJsonObject {{"online", false}}, true);
    HOMEd::quit();
}

void Controller::mqttConnected(void)
{
    mqttSubscribe(m_topicRegister);
    mqttSubscribe(m_topicNotify);
    mqttSubscribe(m_topicPing);

    publishAgentStatus(true);
    m_heartbeatTimer->start(PUSH_HEARTBEAT_INTERVAL);

    logInfo << "Subscribed to" << m_topicRegister << "and" << m_topicNotify;
}

void Controller::heartbeat(void)
{
    publishAgentStatus(true);
}

void Controller::publishAgentStatus(bool online)
{
    QJsonObject json = {{"online", online}};

    if (online)
    {
        json.insert("ts", QDateTime::currentSecsSinceEpoch());
        json.insert("version", PUSH_AGENT_VERSION);
        json.insert("install_id", m_installId);
    }

    mqttPublish(m_topicAgent, json, true);
}

void Controller::publishLastRegister(const QString &device)
{
    mqttPublish(m_topicLastRegister, QJsonObject {
        {"ok", true},
        {"ts", QDateTime::currentSecsSinceEpoch()},
        {"device", device},
        {"install_id", m_installId},
    }, true);
}

void Controller::mqttReceived(const QByteArray &message, const QMqttTopicName &topic)
{
    QString name = topic.name();

    if (name == m_topicPing)
    {
        publishAgentStatus(true);
        return;
    }

    if (name != m_topicRegister && name != m_topicNotify)
        return;

    QJsonDocument document;

    if (message.trimmed().isEmpty())
    {
        document = QJsonDocument(QJsonObject());
    }
    else
    {
        QJsonParseError error;
        document = QJsonDocument::fromJson(message, &error);

        if (error.error != QJsonParseError::NoError)
        {
            logWarning << "Not JSON in" << name << ":" << QString::fromUtf8(message.left(120).constData());
            return;
        }
    }

    if (!document.isObject())
    {
        logWarning << "Not an object in" << name;
        return;
    }

    if (name == m_topicRegister)
        handleRegister(document.object());
    else
        handleNotify(document.object());
}

void Controller::handleRegister(const QJsonObject &json)
{
    QJsonValue tokenValue = json.value("token");
    QString token = tokenValue.toString();

    if (!tokenValue.isString() || token.length() < 20)
    {
        logWarning << "register: bad token";
        return;
    }

    QString device = jsonString(json.value("device"));

    if (device.isEmpty())
        device = jsonString(json.value("name"));

    device = device.left(64);

    QJsonObject body = {
        {"install_id", m_installId},
        {"token", token},
        {"device", device},
    };

    httpPost("/v1/register", body, [this, device](int code, const QString &text) {
        logInfo << "register ->" << code << text.left(160);

        if (code == 200)
            publishLastRegister(device);
    });
}

void Controller::handleNotify(const QJsonObject &json)
{
    QString title = jsonString(json.value("title"));

    if (title.isEmpty())
        title = "HOMEd";

    QString body = jsonString(json.value("body"));

    if (body.isEmpty())
        body = jsonString(json.value("message"));

    QJsonObject payload = {
        {"title", title.left(200)},
        {"body", body.left(2000)},
    };

    if (json.value("data").isObject())
    {
        QJsonObject data;
        QJsonObject source = json.value("data").toObject();

        for (auto it = source.begin(); it != source.end(); it++)
            data.insert(it.key(), jsonString(it.value()).left(200));

        payload.insert("data", data);
    }

    // Картинка к пушу: "image" — путь к локальному JPEG (например, из шаблона {{ camera | <id> }}
    // homed-automation) или HTTP(S)-URL. Файл заливаем в релей, в data.image кладём публичный URL.
    QString image = jsonString(json.value("image"));

    if (!image.isEmpty() && (image.startsWith("http://") || image.startsWith("https://")))
    {
        QJsonObject data = payload.value("data").toObject();
        data.insert("image", image.left(1024));
        payload.insert("data", data);
        sendNotify(payload);
        return;
    }

    if (!image.isEmpty())
    {
        QFile file(image);

        if (file.size() >= 100 && file.size() <= IMAGE_MAX_BYTES && file.open(QFile::ReadOnly))
        {
            QByteArray frame = file.readAll();
            file.close();
            QJsonObject payloadCopy = payload;
            logInfo << "notify: uploading image" << image.left(120) << frame.size() << "bytes";
            httpSend("/v1/image", frame, "image/jpeg", [this, payloadCopy](int code, const QString &text) mutable {
                QJsonObject out = QJsonDocument::fromJson(text.toUtf8()).object();
                QString url = out.value("url").toString();

                if (code == 200 && !url.isEmpty())
                {
                    QJsonObject data = payloadCopy.value("data").toObject();
                    data.insert("image", url.left(1024));
                    payloadCopy.insert("data", data);
                    logInfo << "image uploaded ->" << url.left(120);
                }
                else
                    logWarning << "image upload failed ->" << code << text.left(120);

                sendNotify(payloadCopy);
            });
            return;
        }

        logWarning << "notify: image file unavailable" << image.left(160);
    }

    sendNotify(payload);
}

void Controller::sendNotify(const QJsonObject &payload)
{
    httpPost("/v1/notify", payload, [](int code, const QString &text) {
        logInfo << "notify ->" << code << text.left(160);
    });
}

void Controller::httpPost(const QString &path, const QJsonObject &body, const std::function <void (int, const QString &)> &callback, int attempt)
{
    httpSend(path, QJsonDocument(body).toJson(QJsonDocument::Compact), "application/json; charset=utf-8", callback, attempt);
}

void Controller::httpSend(const QString &path, const QByteArray &payload, const QString &contentType, const std::function <void (int, const QString &)> &callback, int attempt)
{
    QProcess *process = new QProcess(this);
    QTemporaryFile *file = new QTemporaryFile(QDir::tempPath() + "/homed-push-XXXXXX", this);

    if (!file->open())
    {
        logWarning << "Unable to create temporary file for HTTP request";
        delete file;
        delete process;
        callback(0, QString("temporary file error"));
        return;
    }

    file->write(payload);
    file->flush();

    QString url = m_apiBase;

    while (url.endsWith('/'))
        url.chop(1);

    url.append(path);

    QStringList arguments = {
        "--silent", "--show-error",
        "--max-time", QString::number(PUSH_HTTP_TIMEOUT),
        "--connect-timeout", "10",
        "-K", "-",
        "--data-binary", QString("@%1").arg(file->fileName()),
        "--write-out", "\n%{http_code}",
        "--url", url,
    };

    if (!m_caFile.isEmpty() && QFile::exists(m_caFile))
        arguments << "--cacert" << m_caFile;

    QByteArray config;
    config += QString("header = \"Authorization: Bearer %1\"\n").arg(curlEscape(m_key)).toUtf8();
    config += QString("header = \"Content-Type: %1\"\n").arg(contentType);
    config += "user-agent = \"homed-push-agent/1.0\"\n";

    std::shared_ptr <bool> completed(new bool(false));

    auto finish = [=](int code, const QString &text) {
        if (*completed)
            return;

        *completed = true;
        process->deleteLater();
        file->deleteLater();

        bool retry = (code == 0 || code == 429 || code == 500 || code == 502 || code == 503 || code == 504);

        if (retry && attempt + 1 < PUSH_HTTP_ATTEMPTS)
        {
            QTimer::singleShot(1000 + attempt * 2000, this, [=]() {
                httpSend(path, payload, contentType, callback, attempt + 1);
            });
            return;
        }

        callback(code, text);
    };

    connect(process, QOverload <int, QProcess::ExitStatus> ::of(&QProcess::finished), this, [=](int exitCode, QProcess::ExitStatus status) {
        QByteArray out = process->readAllStandardOutput();
        QByteArray err = process->readAllStandardError();
        QString text;
        int code = 0;
        int index = out.lastIndexOf('\n');

        if (index >= 0)
        {
            text = QString::fromUtf8(out.left(index));
            code = out.mid(index + 1).trimmed().toInt();
        }

        if (status != QProcess::NormalExit || exitCode != 0)
        {
            if (code == 0)
                text = QString::fromUtf8(err).trimmed().left(160);
        }

        finish(code, text);
    });

    connect(process, &QProcess::errorOccurred, this, [=](QProcess::ProcessError error) {
        if (error == QProcess::FailedToStart)
            finish(0, QString("unable to start curl"));
    });

    process->start(m_curl, arguments);
    process->write(config);
    process->closeWriteChannel();
}
