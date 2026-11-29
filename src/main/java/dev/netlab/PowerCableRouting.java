package dev.netlab;

import dev.netlab.core.WallCablePath;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Routes FE leads from their rear sockets through the rack and around nearby solid blocks. */
public final class PowerCableRouting {
    private static final double INSIDE_BACK = .455;
    private static final double OUTSIDE = .56;
    private static final int[][] AXIS_ORDERS = {
            {0,2,1}, {2,0,1}, {1,0,2}, {1,2,0}, {0,1,2}, {2,1,0}
    };

    public record Plan(List<WallCablePath.Point> points, String error) {
        public boolean found() { return error.isEmpty(); }
    }

    public static Plan plan(DeviceEntity a,int ap,DeviceEntity b,int bp,List<WallCablePath.Point> anchors,double limit) {
        var level = a.getLevel();
        return plan(level, pos -> !level.isOutsideBuildHeight(pos) && level.hasChunkAt(pos), a,ap,b,bp,anchors,limit);
    }

    static Plan plan(BlockGetter level, Predicate<BlockPos> loaded, DeviceEntity a,int ap,DeviceEntity b,int bp,
                     List<WallCablePath.Point> anchors,double limit) {
        var start = endpoint(level,a,ap);
        var finish = endpoint(level,b,bp);
        if (anchors.isEmpty() && start.interior().contains(b.getBlockPos())) {
            return complete(List.of(start.socket(),start.channel(),finish.channel(),finish.socket()),limit);
        }

        var from = exits(level,loaded,start);
        var to = exits(level,loaded,finish);
        if (from.isEmpty() || to.isEmpty()) return failure("У заднего канала нет свободного выхода. Освободи одну сторону, верх или низ.");

        var middle = new ArrayList<Vec3>();
        for (var waypoint : anchors) {
            var at = CableGeometry.vector(waypoint);
            if (!middle.isEmpty() && !appendLeg(level,loaded,middle,at)) return blocked();
            if (middle.isEmpty()) middle.add(at);
        }

        List<WallCablePath.Point> best = List.of();
        double bestLength = limit + 1e-6;
        for (var source : from) for (var target : to) {
            var out = source.getLast();
            var in = target.getLast();
            double minimum = start.socket().distanceTo(out) + out.distanceTo(in) + in.distanceTo(finish.socket());
            if (minimum > bestLength) continue;

            var full = new ArrayList<>(source);
            if (!middle.isEmpty()) {
                if (!appendLeg(level,loaded,full,middle.getFirst())) continue;
                full.addAll(middle.subList(1,middle.size()));
            }
            if (!appendLeg(level,loaded,full,in)) continue;
            for (int i=target.size()-2;i>=0;i--) full.add(target.get(i));

            var candidate = complete(full,limit);
            if (!candidate.found()) continue;
            double length = WallCablePath.length(candidate.points());
            if (length < bestLength) {
                bestLength = length;
                best = candidate.points();
            }
        }
        return best.isEmpty() ? blocked() : new Plan(best,"");
    }

    private record Endpoint(BlockPos pos, Direction rear, Vec3 socket, Vec3 channel, Set<BlockPos> interior) {}

    private static Endpoint endpoint(BlockGetter level,DeviceEntity host,int port) {
        var pos = host.getBlockPos();
        var rear = PowerGeometry.facing(host);
        var axis = direction(rear);
        var socket = PowerGeometry.assistedPoint(host,port);
        var center = pos.getCenter();
        var channel = socket.add(axis.scale(INSIDE_BACK-socket.subtract(center).dot(axis)));
        var mate = RackBlock.partner(level,pos,host.getBlockState());
        return new Endpoint(pos,rear,socket,channel,mate==null?Set.of(pos):Set.of(pos,mate));
    }

    private static List<List<Vec3>> exits(BlockGetter level,Predicate<BlockPos> loaded,Endpoint endpoint) {
        var result = new ArrayList<List<Vec3>>();
        var pos = endpoint.pos();
        var center = pos.getCenter();
        var rear = endpoint.rear();
        var axis = direction(rear);
        var straight = endpoint.socket().add(axis.scale(OUTSIDE-endpoint.socket().subtract(center).dot(axis)));
        if (clear(level,loaded,endpoint.socket(),straight,endpoint.interior()))
            result.add(List.of(endpoint.socket(),straight));
        for (var side : List.of(rear.getClockWise(),rear.getCounterClockWise(),Direction.UP,Direction.DOWN)) {
            var outward = direction(side);
            double reach = endpoint.interior().contains(pos.relative(side)) ? OUTSIDE+1 : OUTSIDE;
            var outside = endpoint.channel().add(outward.scale(reach-endpoint.channel().subtract(center).dot(outward)));
            if (clear(level,loaded,endpoint.channel(),outside,endpoint.interior())) {
                result.add(List.of(endpoint.socket(),endpoint.channel(),outside));
            }
        }
        return result;
    }

    private static Vec3 direction(Direction side) { return Vec3.atLowerCornerOf(side.getNormal()); }

    private static boolean appendLeg(BlockGetter level,Predicate<BlockPos> loaded,List<Vec3> path,Vec3 end) {
        var start = path.getLast();
        if (clear(level,loaded,start,end,Set.of())) {
            path.add(end);
            return true;
        }
        for (var order : AXIS_ORDERS) {
            var current=start;
            var steps=new ArrayList<Vec3>(3);
            for (int axis : order) {
                var next=switch(axis) {
                    case 0 -> new Vec3(end.x,current.y,current.z);
                    case 1 -> new Vec3(current.x,end.y,current.z);
                    default -> new Vec3(current.x,current.y,end.z);
                };
                if (!clear(level,loaded,current,next,Set.of())) break;
                steps.add(next);
                current=next;
            }
            if (steps.size()==3) {
                path.addAll(steps);
                return true;
            }
        }
        return false;
    }

    private static boolean clear(BlockGetter level,Predicate<BlockPos> loaded,Vec3 a,Vec3 b,Set<BlockPos> inside) {
        if (a.distanceToSqr(b) < 1e-10) return true;
        return !BlockGetter.traverseBlocks(a,b,level,(world,pos)->{
            if (!loaded.test(pos)) return true;
            if (inside.contains(pos)) return null;
            var state=world.getBlockState(pos);
            if (state.isAir()) return null;
            if (state.getCollisionShape(world,pos).clip(a,b,pos)!=null) return true;
            return null;
        }, world->false);
    }

    private static Plan complete(List<Vec3> route,double limit) {
        var points = new ArrayList<WallCablePath.Point>();
        for (var point : route) {
            var at=PowerGeometry.fixedPoint(point);
            if (!points.isEmpty() && points.getLast().distance(at)<1e-7) continue;
            if (points.size()>=2) {
                var previous=points.getLast();
                var before=points.get(points.size()-2);
                if (before.distance(previous)+previous.distance(at)-before.distance(at)<1e-7) points.removeLast();
            }
            points.add(at);
        }
        if (points.size()>WallCablePath.MAX_ANCHORS+2 || !WallCablePath.valid(points,limit))
            return failure("Маршрут превышает допустимую длину или число поворотов.");
        return new Plan(List.copyOf(points),"");
    }

    private static Plan blocked() {
        return failure("Не удалось обойти препятствие. Добавь крепления по свободному пути или выбери другой порт.");
    }

    private static Plan failure(String message) { return new Plan(List.of(),message); }

    private PowerCableRouting() {}
}
