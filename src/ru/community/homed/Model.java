package ru.community.homed;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Модель данных HOMEd: сервисы/инстансы, устройства, endpoints, expose/options, значения.
 * Парсит топики homed-web WebSocket API и складывает всё в память.
 */
public class Model {
    public interface Delegate {
        void subscribe(String topic);
        void publish(String topic, JSONObject message);
        void requestUi();
    }

    public static class DeviceEndpoint {
        public String id;
        public List<String> exposes = new ArrayList<>();
        public JSONObject options = new JSONObject();
        public Map<String, Object> values = new LinkedHashMap<>();

        public Object value(String property) {
            return values.get(property);
        }
    }

    public static class Device {
        public String serviceKey;
        public String id;
        public String name;
        public String note = "";
        public boolean active = true;
        public boolean online = true;
        public boolean hasDeviceTopic = false;
        public long lastSeen;
        public String topicSegment;
        public Map<String, DeviceEndpoint> endpoints = new LinkedHashMap<>();

        public DeviceEndpoint endpoint(String id) {
            DeviceEndpoint e = endpoints.get(id);
            if (e == null) {
                e = new DeviceEndpoint();
                e.id = id;
                endpoints.put(id, e);
            }
            return e;
        }

        public DeviceEndpoint find(String id) {
            return endpoints.get(id);
        }
    }

    public static class Service {
        public String key;
        public String name;
        public String instance;
        public boolean online;
        public boolean namesFlag;
        public String version = "";
        public Map<String, Device> devices = new LinkedHashMap<>();
        public JSONArray automations = new JSONArray();
        public JSONObject states = new JSONObject();

        public String baseName() { return name; }
    }

    public static class RecorderItem {
        public String endpoint;
        public String property;
        public boolean text;
    }

    public final Map<String, Service> services = java.util.Collections.synchronizedMap(new LinkedHashMap<>());
    public java.util.List<Service> serviceList() { synchronized (services) { return new java.util.ArrayList<>(services.values()); } }
    public final List<RecorderItem> recorderItems = new ArrayList<>();
    public JSONArray dashboards = new JSONArray();
    public final Map<String, String> names = new HashMap<>();
    public String webVersion = "";
    public boolean guest;
    public String user = "";
    public Delegate delegate;

    /** устройства, для которых уже запрошены текущие свойства (getProperties) */
    private final Set<String> requested = new HashSet<>();

    public void resetForConnect() {
        requested.clear();
    }

    public void apply(String topic, Object messageObj) {
        if (topic == null) return;
        JSONObject msg = (messageObj instanceof JSONObject) ? (JSONObject) messageObj : null;

        if ("setup".equals(topic)) {
            if (msg != null) {
                guest = msg.optBoolean("guest", false);
                user = msg.optString("user", "");
            }
            return;
        }
        if ("error".equals(topic)) return;
        if ("logout".equals(topic)) return;

        String[] p = topic.split("/");
        if (p.length == 0) return;

        try {
            switch (p[0]) {
                case "service":
                    handleService(p, msg);
                    break;
                case "status":
                    handleStatus(p, msg);
                    break;
                case "expose":
                    handleExpose(p, msg);
                    break;
                case "device":
                    handleDevice(p, msg);
                    break;
                case "fd":
                    handleFd(p, msg);
                    break;
                case "event":
                    // события сервисов (added/removed/updated) — данные придут через status/expose заново
                    break;
                default:
                    break;
            }
        } catch (Exception e) {
            // битое сообщение — не роняем клиент
        }
    }

    static boolean isDeviceService(String name) {
        switch (name) {
            case "web":
            case "recorder":
            case "automation":
            case "camera":
            case "cloud":
            case "mcp":
                return false;
            default:
                return true;
        }
    }

    private Service ensureService(String key, String name, String instance) {
        Service s = services.get(key);
        if (s == null) {
            s = new Service();
            s.key = key;
            s.name = name;
            s.instance = instance;
            services.put(key, s);
        }
        return s;
    }

    private void handleService(String[] p, JSONObject msg) {
        if (p.length < 2) return;
        String key = p.length >= 3 ? p[1] + "/" + p[2] : p[1];
        Service s = ensureService(key, p[1], p.length >= 3 ? p[2] : null);
        boolean online = msg != null && "online".equals(msg.optString("status", ""));
        s.online = online;
        if (online && delegate != null) {
            delegate.subscribe("status/" + key);
            if ("recorder".equals(s.name)) delegate.subscribe("recorder");
            if ("automation".equals(s.name)) delegate.subscribe("event/" + key);
            if (isDeviceService(s.name)) {
                delegate.subscribe("expose/" + key + "/#");
                delegate.subscribe("device/" + key + "/#");
                delegate.subscribe("fd/" + key + "/#");
            }
        }
    }

    private void handleWebStatus(JSONObject msg) {
        if (msg == null) return;
        JSONArray d = msg.optJSONArray("dashboards");
        if (d != null) dashboards = d;
        JSONObject n = msg.optJSONObject("names");
        if (n != null) {
            names.clear();
            java.util.Iterator<String> it = n.keys();
            while (it.hasNext()) {
                String k = it.next();
                names.put(k, n.optString(k, ""));
            }
        }
        webVersion = msg.optString("version", webVersion);
    }

    /** Определяет ключ сервиса по топику status/<...>. */
    private String resolveStatusKey(String[] p) {
        if (p.length == 2) return p[1];
        String k2 = p[1] + "/" + p[2];
        if (services.containsKey(k2)) return k2;
        if (services.containsKey(p[1]) && services.get(p[1]).instance == null) return p[1];
        return k2;
    }

    private void handleStatus(String[] p, JSONObject msg) {
        if (msg == null || p.length < 2) return;
        String key = resolveStatusKey(p);
        String name = p[1];
        String instance = key.contains("/") ? key.substring(key.indexOf('/') + 1) : null;
        Service s = ensureService(key, name, instance);
        s.version = msg.optString("version", s.version);

        if ("web".equals(name)) {
            handleWebStatus(msg);
            return;
        }
        if ("recorder".equals(name)) {
            JSONArray items = msg.optJSONArray("items");
            if (items != null) {
                recorderItems.clear();
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    RecorderItem ri = new RecorderItem();
                    ri.endpoint = it.optString("endpoint", "");
                    ri.property = it.optString("property", "");
                    ri.text = it.optBoolean("text", false);
                    recorderItems.add(ri);
                }
            }
            return;
        }

        s.namesFlag = msg.optBoolean("names", s.namesFlag);

        JSONArray devs = msg.optJSONArray("devices");
        if (devs != null) {
            Map<String, Device> fresh = new LinkedHashMap<>();
            for (int i = 0; i < devs.length(); i++) {
                JSONObject d = devs.optJSONObject(i);
                if (d == null) continue;

                // Координатор ZigBee (logicalType отсутствует/0) в вебе не показывается
                if ("zigbee".equals(name) && d.has("logicalType") && d.optInt("logicalType", 1) == 0) {
                    continue;
                }

                String id = d.has("id") ? d.optString("id") : d.optString("ieeeAddress");
                if (id == null || id.isEmpty()) continue;
                String dname = d.optString("name", "");
                if (dname.isEmpty()) dname = id;

                Device dev = null;
                for (Device old : s.devices.values()) {
                    if (id.equals(old.id) || id.equals(old.name) || id.equals(old.topicSegment)
                            || dname.equals(old.name) || dname.equals(old.topicSegment)) {
                        dev = old;
                        break;
                    }
                }
                if (dev == null) {
                    dev = new Device();
                    dev.serviceKey = key;
                }
                dev.id = id;
                dev.name = dname;
                dev.note = d.optString("note", "");
                dev.active = d.optBoolean("active", true);
                if (d.has("lastSeen")) dev.lastSeen = d.optLong("lastSeen", dev.lastSeen);

                // Встроенные exposes (custom, ble, matter, modbus и др.)
                JSONArray ex = d.optJSONArray("exposes");
                if (ex != null && ex.length() > 0) {
                    DeviceEndpoint ep = dev.endpoint("common");
                    ep.exposes = stringList(ex);
                    JSONObject opts = d.optJSONObject("options");
                    if (opts != null) ep.options = opts;
                }

                fresh.put(id, dev);
            }
            s.devices = fresh;

            // Запрашиваем текущие значения свойств
            if (isDeviceService(name) && delegate != null) {
                for (Device dev : s.devices.values()) {
                    requestProperties(s, dev);
                }
            }
        }

        JSONArray autos = msg.optJSONArray("automations");
        if (autos != null) s.automations = autos;
        JSONObject sts = msg.optJSONObject("states");
        if (sts != null) s.states = sts;
    }

    private void requestProperties(Service s, Device dev) {
        String rk = s.key + "|" + dev.id;
        if (requested.contains(rk)) return;
        requested.add(rk);
        if (delegate == null) return;
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("action", "getProperties");
            cmd.put("device", s.namesFlag ? dev.name : dev.id);
            delegate.publish("command/" + s.key, cmd);
        } catch (JSONException ignored) { }
    }

    /** Разбор топиков device-сервиса: service[/instance]/deviceSeg[/...]. */
    private static class Parts {
        Service service;
        String devSeg;
        String endpointId;
    }

    private Parts resolveDeviceTopic(String[] p) {
        Parts r = new Parts();
        if (p.length < 3) return r;
        String k2 = p[1] + "/" + p[2];
        if (services.containsKey(k2)) {
            r.service = services.get(k2);
            r.devSeg = p.length >= 4 ? p[3] : null;
            r.endpointId = p.length >= 5 ? p[4] : null;
        } else if (services.containsKey(p[1])) {
            r.service = services.get(p[1]);
            r.devSeg = p[2];
            r.endpointId = p.length >= 4 ? p[3] : null;
        }
        return r;
    }

    private Device findDevice(Service s, String seg) {
        if (s == null || seg == null) return null;
        for (Device d : s.devices.values()) {
            if (seg.equals(d.topicSegment) || seg.equals(d.id) || seg.equals(d.name)) {
                d.topicSegment = seg;
                return d;
            }
        }
        return null;
    }

    private void handleExpose(String[] p, JSONObject msg) {
        if (msg == null) return;
        Parts r = resolveDeviceTopic(p);
        if (r.service == null || r.devSeg == null) return;
        Device dev = findDevice(r.service, r.devSeg);
        if (dev == null) {
            dev = new Device();
            dev.serviceKey = r.service.key;
            dev.id = r.devSeg;
            dev.name = r.devSeg;
            dev.topicSegment = r.devSeg;
            r.service.devices.put(dev.id, dev);
        }
        java.util.Iterator<String> it = msg.keys();
        while (it.hasNext()) {
            String epId = it.next();
            if (!"common".equals(epId) && !isEndpointId(epId)) continue;
            JSONObject e = msg.optJSONObject(epId);
            if (e == null) continue;
            JSONArray items = e.optJSONArray("items");
            if (items == null || items.length() == 0) continue;
            DeviceEndpoint ep = dev.endpoint(epId);
            ep.exposes = stringList(items);
            JSONObject opts = e.optJSONObject("options");
            if (opts != null) ep.options = opts;
            normalizeThermostat(ep);
        }
    }

    private static boolean isEndpointId(String s) {
        if (!isNumeric(s)) return false;
        try {
            int n = Integer.parseInt(s);
            return n >= 1 && n <= 255;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Термостат добавляет способность temperature_N (сенсор, °C). */
    private static void normalizeThermostat(DeviceEndpoint ep) {
        for (String ex : ep.exposes) {
            if (!ex.startsWith("thermostat")) continue;
            String tn = ex.replace("thermostat", "temperature");
            try {
                JSONObject o = ep.options.optJSONObject(tn);
                JSONObject no = o != null ? new JSONObject(o.toString()) : new JSONObject();
                no.put("type", "sensor");
                no.put("unit", "°C");
                ep.options.put(tn, no);
            } catch (JSONException ignored) { }
        }
    }

    private void handleDevice(String[] p, JSONObject msg) {
        Parts r = resolveDeviceTopic(p);
        if (r.service == null || r.devSeg == null) return;
        Device dev = findDevice(r.service, r.devSeg);
        if (dev == null) return;
        dev.hasDeviceTopic = true;
        if (msg != null) {
            String st = msg.optString("status", "");
            if ("online".equals(st)) dev.online = true;
            else if ("offline".equals(st)) dev.online = false;
            if (msg.has("lastSeen")) dev.lastSeen = msg.optLong("lastSeen", dev.lastSeen);
        }
    }

    private void handleFd(String[] p, JSONObject msg) {
        Parts r = resolveDeviceTopic(p);
        if (r.service == null || r.devSeg == null || msg == null) return;
        Device dev = findDevice(r.service, r.devSeg);
        if (dev == null) return;
        String epId = r.endpointId != null ? r.endpointId : "common";
        DeviceEndpoint ep = dev.endpoint(epId);
        java.util.Iterator<String> it = msg.keys();
        while (it.hasNext()) {
            String k = it.next();
            ep.values.put(k, msg.opt(k));
        }
    }

    private static List<String> stringList(JSONArray arr) {
        List<String> list = new ArrayList<>();
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            Object o = arr.opt(i);
            if (o instanceof String) list.add((String) o);
        }
        return list;
    }

    public static boolean isNumeric(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    // ---------- expose → свойства ----------

    public static String metaName(String exposeOrProperty) {
        int i = exposeOrProperty.indexOf('_');
        if (i < 0) return exposeOrProperty;
        String tail = exposeOrProperty.substring(i + 1);
        if (isNumeric(tail)) return exposeOrProperty.substring(0, i);
        return exposeOrProperty;
    }

    public static String metaId(String exposeOrProperty) {
        int i = exposeOrProperty.indexOf('_');
        if (i < 0) return null;
        String tail = exposeOrProperty.substring(i + 1);
        return isNumeric(tail) ? tail : null;
    }

    /** Список свойств, дающих данную способность (по логике штатного веба). */
    public static List<String> exposeProperties(String expose, JSONObject options) {
        List<String> list = new ArrayList<>();
        String metaName = metaName(expose);
        String metaId = metaId(expose);
        String suffix = metaId != null ? "_" + metaId : "";

        switch (metaName) {
            case "cover":
                list.add("cover");
                list.add("position");
                break;
            case "light":
            case "media": {
                list.add("status");
                Object controls = options != null ? options.opt(metaName + suffix) : null;
                if (controls instanceof JSONArray) {
                    JSONArray arr = (JSONArray) controls;
                    for (int i = 0; i < arr.length(); i++) {
                        Object o = arr.opt(i);
                        if (o instanceof String) list.add((String) o);
                    }
                }
                break;
            }
            case "lock":
            case "switch":
                list.add("status");
                break;
            case "thermostat": {
                String[] controls = {"targetTemperature", "systemMode", "operationMode", "fanMode", "swingMode", "heatMode"};
                for (String c : controls) {
                    if (options != null && options.has(c + suffix)) list.add(c);
                }
                list.add("temperature");
                if (options != null && options.has("runningStatus" + suffix)) list.add("running");
                break;
            }
            default:
                // свойство с суффиксом (temperature_1): берём мета-имя, суффикс дописывается ниже один раз
                list.add(metaName == null || metaName.isEmpty() ? expose : metaName);
                break;
        }
        if (metaId != null) {
            for (int i = 0; i < list.size(); i++) list.set(i, list.get(i) + "_" + metaId);
        }
        return list;
    }

    /** Находит описание опции для свойства. */
    public static JSONObject optionFor(DeviceEndpoint ep, String property) {
        if (ep == null || ep.options == null) return null;
        JSONObject o = ep.options.optJSONObject(property);
        if (o == null) o = ep.options.optJSONObject(metaName(property));
        return o;
    }

    /** Находит expose, которому принадлежит свойство (для заголовков/иконок). */
    public static String exposeFor(DeviceEndpoint ep, String property) {
        if (ep == null) return null;
        String pn = metaName(property);
        String pid = metaId(property);
        for (String ex : ep.exposes) {
            String en = metaName(ex);
            String eid = metaId(ex);
            if (pid != null && !pid.equals(eid)) continue;
            List<String> props = exposeProperties(ex, ep.options);
            for (String p : props) {
                if (p.equals(property) || metaName(p).equals(pn)) return ex;
            }
        }
        return null;
    }

    public static boolean hasExposes(Device d) {
        if (d == null) return false;
        for (DeviceEndpoint e : d.endpoints.values()) {
            if (!e.exposes.isEmpty()) return true;
        }
        return false;
    }

    public boolean hasRecorder(String endpoint, String property) {
        for (RecorderItem it : recorderItems) {
            if (it.endpoint.equals(endpoint) && it.property.equals(property)) return true;
        }
        return false;
    }

    public RecorderItem recorderItem(String endpoint, String property) {
        for (RecorderItem it : recorderItems) {
            if (it.endpoint.equals(endpoint) && it.property.equals(property)) return it;
        }
        return null;
    }

    /** Устройство по endpoint-строке "serviceBase/deviceId[/endpointId]"; предпочитаем живое и с exposes. */
    public Device findDeviceByEndpoint(String endpoint) {
        if (endpoint == null) return null;
        String[] p = endpoint.split("/");
        if (p.length < 2) return null;
        String svcBase = p[0];
        String devId = p[1];
        Device best = null;
        for (Service s : serviceList()) {
            if (!s.name.equals(svcBase)) continue;
            for (Device d : s.devices.values()) {
                if (!(d.id.equals(devId) || d.name.equals(devId) || devId.equals(d.topicSegment))) continue;
                boolean good = hasExposes(d);
                if (best == null) { best = d; continue; }
                boolean bestGood = hasExposes(best);
                if (good && !bestGood) best = d;
                else if (good == bestGood && s.online && !services.get(best.serviceKey).online) best = d;
            }
        }
        return best;
    }

    public static String endpointOf(Service s, Device d, String endpointId) {
        String base = s.name + "/" + d.id;
        if (endpointId != null && !"common".equals(endpointId)) base += "/" + endpointId;
        return base;
    }

    public Service serviceOf(Device d) {
        return d == null ? null : services.get(d.serviceKey);
    }
}
