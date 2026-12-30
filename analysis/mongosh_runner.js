const e = process.env;
const target = e.MONGOSH_TARGET_SCRIPT;

function database(prefix) {
  const key = `MONGODB_${prefix}`;
  const host = e[`${key}_HOST`];
  const port = e[`${key}_PORT`];
  const name = e[`${key}_DATABASE`];
  const username = e[`${key}_USERNAME`];
  const password = e[`${key}_PASSWORD`];
  const authSource = e[`${key}_AUTHENTICATION_DATABASE`];
  if (!host || !port || !name || !username || !password || !authSource || username.startsWith("请填写") || password.startsWith("请填写") || authSource.startsWith("请填写")) {
    throw new Error(`请在 application.yml 中填写 mongodb.${prefix.toLowerCase()} 的独立连接信息。`);
  }
  const encode = value => encodeURIComponent(value).replace(/[!'()*]/g, c =>
    "%" + c.charCodeAt(0).toString(16).toUpperCase());
  const uri = `mongodb://${encode(username)}:${encode(password)}@${host}:${port}/${encode(name)}?directConnection=true&authSource=${encode(authSource)}`;
  return connect(uri);
}

if (!target) throw new Error("MONGOSH_TARGET_SCRIPT is required.");
globalThis.MONGO_SMARTCARE = database("SMARTCARE");
globalThis.MONGO_DATACENTER = database("DATACENTER");
globalThis.MONGO_REGISTRY = database("REGISTRY");
load(target);
