/*******************************************************************************
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors: see the git history
 ******************************************************************************/
package org.eclipse.emf.emfstore.performance.test.scenario;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A TCP proxy between an EMFStore client and server that simulates a slow network and counts traffic.
 * <p>
 * Each direction is a link with a one-way delay and an optional bandwidth limit, shared by all
 * connections. Data is delivered in the order it was sent, at the time it would arrive over such a link,
 * so several requests in flight are not delayed one after another.
 * </p>
 * <p>
 * The proxy counts bytes in each direction, connections, and round trips. A round trip is counted each
 * time the client sends after the server has answered on the same connection, and for the first data on
 * each connection. Because EMFStore talks TLS, this includes the TLS handshake; it is the number of times
 * the client waits for the network, which is what a high-latency link makes expensive.
 * </p>
 */
public final class LatencyProxy implements AutoCloseable {

	private static final int BUFFER_SIZE = 16 * 1024;
	private static final byte[] END = new byte[0];

	private final String targetHost;
	private final int targetPort;
	private final Link up;
	private final Link down;
	private final ServerSocket serverSocket;
	private final Set<Socket> sockets = new HashSet<Socket>();
	private final AtomicLong bytesUp = new AtomicLong();
	private final AtomicLong bytesDown = new AtomicLong();
	private final AtomicLong roundTrips = new AtomicLong();
	private final AtomicLong connections = new AtomicLong();
	private volatile boolean closed;

	/**
	 * Starts a proxy on a free local port.
	 *
	 * @param targetHost the server host
	 * @param targetPort the server port
	 * @param oneWayDelayMillis the delay added in each direction, so a round trip costs twice this
	 * @param bytesPerSecond the bandwidth of each direction, or 0 for no limit
	 * @throws IOException if the port cannot be opened
	 */
	public LatencyProxy(String targetHost, int targetPort, long oneWayDelayMillis, long bytesPerSecond)
		throws IOException {
		this.targetHost = targetHost;
		this.targetPort = targetPort;
		up = new Link(oneWayDelayMillis, bytesPerSecond);
		down = new Link(oneWayDelayMillis, bytesPerSecond);
		serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
		final Thread acceptor = new Thread(new Runnable() {
			public void run() {
				accept();
			}
		}, "LatencyProxy-accept"); //$NON-NLS-1$
		acceptor.setDaemon(true);
		acceptor.start();
	}

	/**
	 * @return the local port clients should connect to
	 */
	public int getPort() {
		return serverSocket.getLocalPort();
	}

	/**
	 * @return the traffic counted since the last reset
	 */
	public Traffic snapshot() {
		return new Traffic(roundTrips.get(), bytesUp.get(), bytesDown.get(), connections.get());
	}

	/**
	 * Sets all counters to zero.
	 */
	public void reset() {
		roundTrips.set(0);
		bytesUp.set(0);
		bytesDown.set(0);
		connections.set(0);
	}

	private void accept() {
		while (!closed) {
			try {
				final Socket client = serverSocket.accept();
				final Socket server = new Socket();
				try {
					server.connect(new InetSocketAddress(targetHost, targetPort));
				} catch (final IOException ex) {
					closeQuietly(server);
					closeQuietly(client);
					throw ex;
				}
				client.setTcpNoDelay(true);
				server.setTcpNoDelay(true);
				synchronized (sockets) {
					sockets.add(client);
					sockets.add(server);
				}
				connections.incrementAndGet();
				final Connection connection = new Connection(client, server);
				pump(client, server, up, bytesUp, connection, true);
				pump(server, client, down, bytesDown, connection, false);
			} catch (final IOException ex) {
				if (!closed) {
					// a failed connect shows up as a failed call in the scenario
					continue;
				}
			}
		}
	}

	private void pump(final Socket from, final Socket to, final Link link, final AtomicLong counter,
		final Connection connection, final boolean clientToServer) {
		final LinkedBlockingQueue<Chunk> queue = new LinkedBlockingQueue<Chunk>();
		final Thread reader = new Thread(new Runnable() {
			public void run() {
				final byte[] buffer = new byte[BUFFER_SIZE];
				try {
					final InputStream in = from.getInputStream();
					int read;
					while ((read = in.read(buffer)) != -1) {
						if (read == 0) {
							continue;
						}
						counter.addAndGet(read);
						if (connection.turn(clientToServer)) {
							roundTrips.incrementAndGet();
						}
						queue.put(new Chunk(Arrays.copyOf(buffer, read), link.arrival(read)));
					}
				} catch (final IOException ex) {
					// the connection was closed
				} catch (final InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				queue.add(new Chunk(END, link.arrival(0)));
			}
		}, "LatencyProxy-read"); //$NON-NLS-1$
		final Thread writer = new Thread(new Runnable() {
			public void run() {
				try {
					final OutputStream out = to.getOutputStream();
					while (true) {
						final Chunk chunk = queue.take();
						final long wait = chunk.deliverAt - System.nanoTime();
						if (wait > 0) {
							TimeUnit.NANOSECONDS.sleep(wait);
						}
						if (chunk.data == END) {
							to.shutdownOutput();
							return;
						}
						out.write(chunk.data);
						out.flush();
					}
				} catch (final IOException ex) {
					closeQuietly(from);
				} catch (final InterruptedException ex) {
					Thread.currentThread().interrupt();
				} finally {
					if (connection.finished()) {
						release(connection);
					}
				}
			}
		}, "LatencyProxy-write"); //$NON-NLS-1$
		reader.setDaemon(true);
		writer.setDaemon(true);
		reader.start();
		writer.start();
	}

	/**
	 * Stops the proxy and closes all its connections.
	 */
	public void close() {
		closed = true;
		closeQuietly(serverSocket);
		synchronized (sockets) {
			for (final Socket socket : sockets) {
				closeQuietly(socket);
			}
			sockets.clear();
		}
	}

	/** Closes a connection whose both directions have ended, or a client that opens many would use up the files. */
	private void release(Connection connection) {
		closeQuietly(connection.client);
		closeQuietly(connection.server);
		synchronized (sockets) {
			sockets.remove(connection.client);
			sockets.remove(connection.server);
		}
	}

	private static void closeQuietly(AutoCloseable closeable) {
		try {
			closeable.close();
		} catch (final Exception ex) {
			// already closed
		}
	}

	/**
	 * One direction of the simulated network.
	 */
	private static final class Link {
		private final long delayNanos;
		private final long bytesPerSecond;
		private long nextFree;

		Link(long delayMillis, long bytesPerSecond) {
			delayNanos = TimeUnit.MILLISECONDS.toNanos(delayMillis);
			this.bytesPerSecond = bytesPerSecond;
		}

		/**
		 * @return when data of this size, sent now, arrives at the other end
		 */
		synchronized long arrival(int size) {
			final long now = System.nanoTime();
			long sent = now;
			if (bytesPerSecond > 0) {
				final long start = Math.max(now, nextFree);
				sent = start + size * TimeUnit.SECONDS.toNanos(1) / bytesPerSecond;
				nextFree = sent;
			}
			return sent + delayNanos;
		}
	}

	/**
	 * Tracks which side of a connection sent last.
	 */
	private static final class Connection {
		private final Socket client;
		private final Socket server;
		private Boolean lastFromClient;
		private int finished;

		Connection(Socket client, Socket server) {
			this.client = client;
			this.server = server;
		}

		/** One direction has ended. Returns whether it was the last. */
		synchronized boolean finished() {
			finished++;
			return finished == 2;
		}

		/**
		 * @return whether this data starts a new round trip
		 */
		synchronized boolean turn(boolean fromClient) {
			final boolean starts = fromClient && !Boolean.TRUE.equals(lastFromClient);
			lastFromClient = fromClient;
			return starts;
		}
	}

	private static final class Chunk {
		private final byte[] data;
		private final long deliverAt;

		Chunk(byte[] data, long deliverAt) {
			this.data = data;
			this.deliverAt = deliverAt;
		}
	}

	/**
	 * Traffic counted by the proxy.
	 */
	public static final class Traffic {
		private final long roundTrips;
		private final long bytesUp;
		private final long bytesDown;
		private final long connections;

		Traffic(long roundTrips, long bytesUp, long bytesDown, long connections) {
			this.roundTrips = roundTrips;
			this.bytesUp = bytesUp;
			this.bytesDown = bytesDown;
			this.connections = connections;
		}

		/**
		 * @return the number of times the client waited for the server
		 */
		public long getRoundTrips() {
			return roundTrips;
		}

		/**
		 * @return bytes sent from client to server
		 */
		public long getBytesUp() {
			return bytesUp;
		}

		/**
		 * @return bytes sent from server to client
		 */
		public long getBytesDown() {
			return bytesDown;
		}

		/**
		 * @return the number of TCP connections opened
		 */
		public long getConnections() {
			return connections;
		}

		/**
		 * @param earlier an earlier snapshot of the same proxy
		 * @return the traffic between the two snapshots
		 */
		public Traffic minus(Traffic earlier) {
			return new Traffic(roundTrips - earlier.roundTrips, bytesUp - earlier.bytesUp,
				bytesDown - earlier.bytesDown, connections - earlier.connections);
		}
	}
}
