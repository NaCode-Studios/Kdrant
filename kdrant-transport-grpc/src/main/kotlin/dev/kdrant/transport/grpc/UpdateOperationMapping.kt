package dev.kdrant.transport.grpc

import dev.kdrant.model.PointsUpdateOperation
import qdrant.Points
import qdrant.Points.PointsUpdateOperation as Proto

/**
 * The operations of a `batchUpdate`, one function each.
 *
 * @property shardKeys goes on each operation, because the batch as a whole has no place for it.
 */
internal class UpdateOperationMapping(private val shardKeys: Points.ShardKeySelector?) {

    fun toProto(operation: PointsUpdateOperation): Proto = Proto.newBuilder().apply {
        when (operation) {
            is PointsUpdateOperation.Upsert -> upsert = upsert(operation)
            is PointsUpdateOperation.Delete -> deletePoints = delete(operation)
            is PointsUpdateOperation.SetPayload -> setPayload = setPayload(operation)
            is PointsUpdateOperation.OverwritePayload -> overwritePayload = overwritePayload(operation)
            is PointsUpdateOperation.DeletePayload -> deletePayload = deletePayload(operation)
            is PointsUpdateOperation.ClearPayload -> clearPayload = clearPayload(operation)
            is PointsUpdateOperation.UpdateVectors -> updateVectors = updateVectors(operation)
            is PointsUpdateOperation.DeleteVectors -> deleteVectors = deleteVectors(operation)
        }
    }.build()

    private fun upsert(operation: PointsUpdateOperation.Upsert): Proto.PointStructList =
        Proto.PointStructList.newBuilder().apply {
            addAllPoints(operation.points.map(PointMapping::pointToProto))
            operation.condition?.mode?.let { updateMode = OptionsMapping.updateMode(it) }
            operation.condition?.filter?.let { updateFilter = FilterMapping.toProto(it) }
            shardKeys?.let { shardKeySelector = it }
        }.build()

    private fun delete(operation: PointsUpdateOperation.Delete): Proto.DeletePoints =
        Proto.DeletePoints.newBuilder().apply {
            points = RequestMapping.pointsSelector(operation.selector)
            shardKeys?.let { shardKeySelector = it }
        }.build()

    private fun setPayload(operation: PointsUpdateOperation.SetPayload): Proto.SetPayload =
        Proto.SetPayload.newBuilder().apply {
            putAllPayload(PayloadMapping.toProto(operation.payload))
            pointsSelector = RequestMapping.pointsSelector(operation.selector)
            operation.key?.let { key = it }
            shardKeys?.let { shardKeySelector = it }
        }.build()

    private fun overwritePayload(operation: PointsUpdateOperation.OverwritePayload): Proto.OverwritePayload =
        Proto.OverwritePayload.newBuilder().apply {
            putAllPayload(PayloadMapping.toProto(operation.payload))
            pointsSelector = RequestMapping.pointsSelector(operation.selector)
            shardKeys?.let { shardKeySelector = it }
        }.build()

    private fun deletePayload(operation: PointsUpdateOperation.DeletePayload): Proto.DeletePayload =
        Proto.DeletePayload.newBuilder().apply {
            addAllKeys(operation.keys)
            pointsSelector = RequestMapping.pointsSelector(operation.selector)
            shardKeys?.let { shardKeySelector = it }
        }.build()

    private fun clearPayload(operation: PointsUpdateOperation.ClearPayload): Proto.ClearPayload =
        Proto.ClearPayload.newBuilder().apply {
            points = RequestMapping.pointsSelector(operation.selector)
            shardKeys?.let { shardKeySelector = it }
        }.build()

    private fun updateVectors(operation: PointsUpdateOperation.UpdateVectors): Proto.UpdateVectors =
        Proto.UpdateVectors.newBuilder().apply {
            addAllPoints(operation.points.map(RequestMapping::pointVectors))
            operation.onlyIf?.let { updateFilter = FilterMapping.toProto(it) }
            shardKeys?.let { shardKeySelector = it }
        }.build()

    private fun deleteVectors(operation: PointsUpdateOperation.DeleteVectors): Proto.DeleteVectors =
        Proto.DeleteVectors.newBuilder().apply {
            pointsSelector = RequestMapping.pointsSelector(operation.selector)
            setVectors(Points.VectorsSelector.newBuilder().addAllNames(operation.vectors))
            shardKeys?.let { shardKeySelector = it }
        }.build()
}
