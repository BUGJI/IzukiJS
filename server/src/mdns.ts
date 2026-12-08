import { Bonjour } from "bonjour-service";
import type { ServerConfig } from "./config.js";

export interface MdnsHandle {
  stop(): void;
}

/**
 * 注册 `_izukijs._tcp`，供设备端「搜索局域网控制器」发现。
 * 发现只返回地址；配对仍然需要 enroll 令牌或设备密钥。
 */
export function advertiseMdns(config: ServerConfig): MdnsHandle | null {
  if (!config.mdnsEnabled) return null;
  try {
    const bonjour = new Bonjour();
    const service = bonjour.publish({
      name: config.mdnsName,
      type: "izukijs",
      port: config.mdnsPort,
      txt: {
        path: "/v1/device",
        tls: config.mdnsTls ? "1" : "0",
      },
    });
    return {
      stop: () => {
        try {
          service.stop?.();
        } finally {
          bonjour.destroy();
        }
      },
    };
  } catch {
    return null;
  }
}
