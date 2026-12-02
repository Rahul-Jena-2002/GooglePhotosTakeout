async function requestDodo(host, key, method, path, body, deadline) {
  if (host !== "test.dodopayments.com" && host !== "live.dodopayments.com") {
    throw new Error("Invalid payment host");
  }
  if (!path.startsWith("/")) throw new Error("Invalid payment path");
  const headers = { Authorization: `Bearer ${key}`, Accept: "application/json" };
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const timeout = AbortSignal.timeout(10_000);
  const response = await fetch(`https://${host}${path}`, {
    method,
    headers,
    body,
    redirect: "manual",
    signal: deadline ? AbortSignal.any([deadline, timeout]) : timeout,
  });
  return { statusCode: response.status, body: await response.text() };
}

async function fetchDodoCatalogue(host, key) {
  const deadline = AbortSignal.timeout(15_000);
  const products = [];
  const pageSize = 100;
  for (let page = 0; page < 20; page++) {
    const response = await requestDodo(host, key, "GET", `/products?page_size=${pageSize}&page_number=${page}`, undefined, deadline);
    if (response.statusCode !== 200) throw new Error("Dodo product catalogue lookup failed");
    const data = JSON.parse(response.body);
    const items = Array.isArray(data) ? data : [data?.items, data?.data].find(Array.isArray);
    if (!items || items.length > pageSize) throw new Error("Invalid Dodo product catalogue page");
    products.push(...items);
    if (items.length < pageSize) return products;
  }
  throw new Error("Dodo product catalogue lookup exceeded the page limit");
}

module.exports = { requestDodo, fetchDodoCatalogue };
