use serde::Serialize;
use serde_json::{json, Map, Value};

pub struct EngineError(String);

impl EngineError {
    pub fn internal(message: impl Into<String>) -> Self {
        Self(message.into())
    }
    pub fn to_json(&self) -> String {
        json!({ "ok": false, "code": "INTERNAL", "message": self.0 }).to_string()
    }
}

pub fn panic_envelope() -> String {
    EngineError::internal("Something went wrong inside the ad blocker").to_json()
}

pub fn ok_empty() -> String {
    json!({ "ok": true }).to_string()
}

pub fn ok_envelope<T: Serialize>(payload: &T) -> String {
    let mut m = Map::new();
    m.insert("ok".into(), Value::Bool(true));
    match serde_json::to_value(payload) {
        Ok(Value::Object(o)) => m.extend(o),
        Ok(Value::Null) => {}
        Ok(other) => {
            m.insert("value".into(), other);
        }
        Err(_) => return EngineError::internal("Couldn't encode the answer").to_json(),
    }
    Value::Object(m).to_string()
}
