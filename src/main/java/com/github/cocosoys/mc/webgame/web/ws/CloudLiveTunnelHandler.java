package com.github.cocosoys.mc.webgame.web.ws;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 云游戏直播的 WebSocket 隧道：把浏览器这一侧的 WS 字节流原样接到云机 stream-server。
 *
 * <p>为什么不复用 SOYS 的 upstream：那条链路是 HTTP 代理，不处理
 * {@code Upgrade: websocket}（升级请求会落到 SPA 处理器返回 200，浏览器 1006）。
 * 这里按 TCP 字节流双向 pipe，既不需要认识 WS 帧，也不需要认识 selkies 的协议版本，
 * 云机换实现、换路径都不用改代码。</p>
 */
public final class CloudLiveTunnelHandler extends ChannelInboundHandlerAdapter {

    private static final Logger LOG = Logger.getLogger(CloudLiveTunnelHandler.class.getName());

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "webgame-cloud-live");
        t.setDaemon(true);
        return t;
    });

    private static volatile SSLContext TRUST_ALL;

    private final String host;
    private final int port;
    private final boolean tls;
    /** 已改写成上游路径的完整请求头（含 \r\n\r\n）。 */
    private final byte[] request;

    private volatile Socket socket;
    private volatile OutputStream upstream;
    private volatile boolean closed;

    public CloudLiveTunnelHandler(String host, int port, boolean tls, byte[] request) {
        this.host = host;
        this.port = port;
        this.tls = tls;
        this.request = request;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        POOL.execute(() -> run(ctx));
    }

    private void run(ChannelHandlerContext ctx) {
        try {
            Socket s;
            if (tls) {
                SSLSocket ssl = (SSLSocket) trustAll().getSocketFactory().createSocket();
                ssl.setUseClientMode(true);
                s = ssl;
            } else {
                s = new Socket();
            }
            s.connect(new InetSocketAddress(host, port), 8000);
            s.setTcpNoDelay(true);
            if (s instanceof SSLSocket) {
                ((SSLSocket) s).startHandshake();
            }
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            socket = s;
            upstream = out;
            out.write(request);
            out.flush();

            byte[] buf = new byte[16384];
            int n;
            while (!closed && (n = in.read(buf)) > 0) {
                ctx.channel().writeAndFlush(Unpooled.wrappedBuffer(Arrays.copyOf(buf, n)));
            }
        } catch (Throwable t) {
            if (!closed) {
                LOG.log(Level.FINE, "云直播隧道断开 " + host + ":" + port + " -> " + t);
            }
        } finally {
            closeAll(ctx);
        }
    }

    private void closeAll(ChannelHandlerContext ctx) {
        closed = true;
        try {
            Socket s = socket;
            if (s != null) {
                s.close();
            }
        } catch (Throwable ignored) {
            // 关闭失败不影响主流程
        }
        if (ctx.channel().isActive()) {
            ctx.close();
        }
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof ByteBuf)) {
            ctx.fireChannelRead(msg);
            return;
        }
        ByteBuf buf = (ByteBuf) msg;
        try {
            OutputStream out = upstream;
            if (out == null) {
                return; // 上游还没连上：浏览器这侧还没发帧，丢弃即可
            }
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            synchronized (this) {
                out.write(bytes);
                out.flush();
            }
        } catch (Throwable t) {
            LOG.log(Level.FINE, "云直播隧道上行写入失败: " + t);
            closeAll(ctx);
        } finally {
            buf.release();
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        closeAll(ctx);
        ctx.fireChannelInactive();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.log(Level.FINE, "云直播隧道异常: " + cause);
        closeAll(ctx);
    }

    /** 内网自签证书用的"全信任"上下文（只在目标被判为内网时使用）。 */
    private static SSLContext trustAll() {
        SSLContext local = TRUST_ALL;
        if (local != null) {
            return local;
        }
        synchronized (CloudLiveTunnelHandler.class) {
            if (TRUST_ALL == null) {
                try {
                    SSLContext c = SSLContext.getInstance("TLS");
                    c.init(null, new TrustManager[]{new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public void checkServerTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public X509Certificate[] getAcceptedIssuers() {
                            return new X509Certificate[0];
                        }
                    }}, null);
                    TRUST_ALL = c;
                } catch (Throwable t) {
                    throw new IllegalStateException("无法构建 TLS 上下文", t);
                }
            }
            return TRUST_ALL;
        }
    }
}
