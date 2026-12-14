package dev.maccon.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class SavedMacs {
    final List<Mac> entries = new ArrayList<>();
    String active = "";

    static final class Mac {
        final String id;
        final String name;
        final PairingClient.Credential credential;
        final List<RemoteApi.Endpoint> endpoints;

        Mac(String id, String name, PairingClient.Credential credential, List<RemoteApi.Endpoint> endpoints) {
            this.id = id;
            this.name = name;
            this.credential = credential;
            this.endpoints = endpoints;
        }

        JSONObject json() throws Exception {
            JSONArray routes = new JSONArray();
            for (RemoteApi.Endpoint endpoint : endpoints) routes.put(endpoint.json());
            return new JSONObject().put("id", id).put("name", name).put("key", credential.key)
                    .put("client", credential.client).put("endpoints", routes);
        }
    }

    static SavedMacs load(JSONObject config) throws Exception {
        SavedMacs saved = new SavedMacs();
        JSONArray entries = config.optJSONArray("macs");
        if (entries == null) {
            JSONObject legacy = config.optJSONObject("mac");
            if (legacy != null) {
                Mac mac = parse(legacy);
                saved.entries.add(mac);
                saved.active = mac.id;
            }
        } else {
            for (int index = 0; index < entries.length(); index++) saved.entries.add(parse(entries.getJSONObject(index)));
            saved.active = config.optString("activeMac");
        }
        return saved;
    }

    private static Mac parse(JSONObject source) throws Exception {
        JSONArray endpoints = source.getJSONArray("endpoints");
        List<RemoteApi.Endpoint> routes = new ArrayList<>();
        for (int index = 0; index < endpoints.length(); index++) {
            routes.add(RemoteApi.Endpoint.from(endpoints.getJSONObject(index)));
        }
        return new Mac(source.getString("id"), source.getString("name"),
                new PairingClient.Credential(source.optString("client"), source.getString("key")), routes);
    }

    JSONObject json() throws Exception {
        JSONArray list = new JSONArray();
        for (Mac mac : entries) list.put(mac.json());
        return new JSONObject().put("macs", list).put("activeMac", active);
    }

    Mac find(String id) {
        for (Mac mac : entries) if (mac.id.equals(id)) return mac;
        return null;
    }

    Mac find(RemoteApi.Endpoint selected) {
        for (Mac mac : entries) for (RemoteApi.Endpoint endpoint : mac.endpoints) {
            if (endpoint.label().equalsIgnoreCase(selected.label())) return mac;
        }
        return null;
    }

    void remember(Mac mac, RemoteApi.Endpoint endpoint) {
        Mac old = find(mac.id);
        List<RemoteApi.Endpoint> routes = new ArrayList<>();
        routes.add(endpoint);
        if (old != null) for (RemoteApi.Endpoint prior : old.endpoints) {
            if (!prior.route.equals(endpoint.route)) routes.add(prior);
        }
        int index = entries.indexOf(old);
        Mac updated = new Mac(mac.id, mac.name, mac.credential, routes);
        if (index < 0) entries.add(updated);
        else entries.set(index, updated);
        active = mac.id;
    }

    void remove(Mac mac) {
        entries.remove(mac);
        if (active.equals(mac.id)) active = entries.isEmpty() ? "" : entries.get(0).id;
    }
}
