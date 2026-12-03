#!/usr/bin/env python3
"""Native ROS 1, ROS 2 and Cyclone DDS endpoints for TimedLongTopicBridge."""

import argparse
import os
import sys
import threading
import time


def receive(kind):
    for line in sys.stdin:
        seconds, nanos, sample = line.split()
        sec, nsec = int(seconds), int(nanos)
        if kind == "TimedDouble":
            value = float(sample)
        elif kind == "TimedBoolean":
            if sample not in ("0", "1"):
                raise ValueError("invalid Boolean sample")
            value = sample == "1"
        else:
            value = int(sample)
            if not -(2**31) <= value < 2**31:
                raise ValueError("sample outside the IDL long range")
        if not 0 <= sec < 2**32 or not 0 <= nsec < 10**9:
            raise ValueError("TimedLong value or timestamp outside the IDL range")
        yield sec, nsec, value


class Output:
    def __init__(self, stream):
        self.stream = stream
        self.lock = threading.Lock()
        self.ready = False

    def start(self):
        with self.lock:
            print("READY", file=self.stream, flush=True)
            self.ready = True

    def send(self, sec, nsec, value):
        if isinstance(value, bool):
            value = int(value)
        with self.lock:
            if self.ready:
                print(f"{sec}\t{nsec}\t{value}", file=self.stream, flush=True)

    def send_ros(self, message):
        sec, nsec = divmod(time.time_ns(), 10**9)
        self.send(sec, nsec, message.data)


def ros1(args, output):
    import rospy
    from std_msgs.msg import Bool, Float64, Int32

    message = {"TimedLong": Int32, "TimedDouble": Float64, "TimedBoolean": Bool}[args.type]

    rospy.init_node("openrtm_timed_long", anonymous=True, disable_signals=True)
    try:
        if args.direction == "publish":
            publisher = rospy.Publisher(args.topic, message, queue_size=args.depth,
                                        latch=args.durability == "transient_local")
            output.start()
            for _, _, value in receive(args.type):
                publisher.publish(message(data=value))
        else:
            subscriber = rospy.Subscriber(args.topic, message, output.send_ros, queue_size=args.depth)
            try:
                output.start()
                rospy.spin()
            finally:
                subscriber.unregister()
    finally:
        rospy.signal_shutdown("bridge stopped")


def ros2(args, output):
    import uuid

    import rclpy
    from rclpy.qos import DurabilityPolicy, QoSProfile, ReliabilityPolicy
    from std_msgs.msg import Bool, Float64, Int32

    message = {"TimedLong": Int32, "TimedDouble": Float64, "TimedBoolean": Bool}[args.type]

    reliability = (ReliabilityPolicy.RELIABLE if args.reliability == "reliable"
                   else ReliabilityPolicy.BEST_EFFORT)
    durability = (DurabilityPolicy.TRANSIENT_LOCAL if args.durability == "transient_local"
                  else DurabilityPolicy.VOLATILE)
    qos = QoSProfile(depth=args.depth, reliability=reliability, durability=durability)
    rclpy.init(args=[], domain_id=args.domain)
    try:
        node = rclpy.create_node("openrtm_timed_long_" + uuid.uuid4().hex)
        try:
            if args.direction == "publish":
                publisher = node.create_publisher(message, args.topic, qos)
                output.start()
                for _, _, value in receive(args.type):
                    publisher.publish(message(data=value))
            else:
                node.create_subscription(message, args.topic, output.send_ros, qos)
                output.start()
                rclpy.spin(node)
        finally:
            node.destroy_node()
    finally:
        rclpy.try_shutdown()


def dds(args, output):
    from dataclasses import dataclass

    from cyclonedds.domain import DomainParticipant
    from cyclonedds.idl import IdlStruct
    from cyclonedds.idl.types import float64, int32, uint32
    from cyclonedds.pub import DataWriter
    from cyclonedds.qos import Policy, Qos
    from cyclonedds.sub import DataReader
    from cyclonedds.topic import Topic
    from cyclonedds.util import duration

    @dataclass
    class Time(IdlStruct, typename="RTC::Time"):
        sec: uint32
        nsec: uint32

    @dataclass
    class TimedLong(IdlStruct, typename="RTC::TimedLong"):
        tm: Time
        data: int32

    @dataclass
    class TimedDouble(IdlStruct, typename="RTC::TimedDouble"):
        tm: Time
        data: float64

    @dataclass
    class TimedBoolean(IdlStruct, typename="RTC::TimedBoolean"):
        tm: Time
        data: bool

    participant = DomainParticipant(args.domain)
    message = {"TimedLong": TimedLong, "TimedDouble": TimedDouble, "TimedBoolean": TimedBoolean}[args.type]
    topic = Topic(participant, args.topic, message)
    reliability = (Policy.Reliability.Reliable(duration(milliseconds=100))
                   if args.reliability == "reliable" else Policy.Reliability.BestEffort)
    durability = (Policy.Durability.TransientLocal if args.durability == "transient_local"
                  else Policy.Durability.Volatile)
    qos = Qos(reliability, durability, Policy.History.KeepLast(args.depth))
    if args.direction == "publish":
        writer = DataWriter(participant, topic, qos=qos)
        output.start()
        for sec, nsec, value in receive(args.type):
            writer.write(message(Time(sec, nsec), value))
    else:
        reader = DataReader(participant, topic, qos=qos)
        output.start()
        for sample in reader.take_iter(timeout=duration(infinite=True)):
            if isinstance(sample, message):
                output.send(sample.tm.sec, sample.tm.nsec, sample.data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--backend", choices=("ros1", "ros2", "dds"), required=True)
    parser.add_argument("--direction", choices=("publish", "subscribe"), required=True)
    parser.add_argument("--topic", required=True)
    parser.add_argument("--depth", type=int, required=True)
    parser.add_argument("--reliability", choices=("reliable", "best_effort"), required=True)
    parser.add_argument("--domain", type=int, required=True)
    parser.add_argument("--type", choices=("TimedLong", "TimedDouble", "TimedBoolean"), default="TimedLong")
    parser.add_argument("--durability", choices=("volatile", "transient_local"), default="volatile")
    args = parser.parse_args()
    if not args.topic.strip() or not 1 <= args.depth <= 4096 or not 0 <= args.domain <= 232:
        parser.error("invalid topic, depth or domain")
    if args.backend == "ros1" and args.reliability != "reliable":
        parser.error("ROS 1 uses the default reliable TCPROS transport")

    # Keep native middleware logs off the private stdout protocol.
    sys.stdout.flush()
    with os.fdopen(os.dup(sys.stdout.fileno()), "w", encoding="ascii") as stream:
        os.dup2(sys.stderr.fileno(), sys.stdout.fileno())
        {"ros1": ros1, "ros2": ros2, "dds": dds}[args.backend](args, Output(stream))


if __name__ == "__main__":
    main()
